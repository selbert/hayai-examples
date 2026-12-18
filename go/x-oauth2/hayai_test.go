package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

// Mock-HTTP tests: no live Hayai, no real credentials (placeholders only).
func testClient(t *testing.T, apiHandler http.HandlerFunc) (*Client, *[]string) {
	t.Helper()
	return testClientWithTokenHandler(t, apiHandler, func(w http.ResponseWriter, r *http.Request) {
		// x/oauth2 parses the token response by Content-Type, like the
		// real identity provider's JSON reply.
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]any{"access_token": "test-jwt", "expires_in": 300})
	})
}

func testClientWithTokenHandler(t *testing.T, apiHandler, tokenHandler http.HandlerFunc) (*Client, *[]string) {
	t.Helper()
	tokenBodies := &[]string{}
	tokenServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		*tokenBodies = append(*tokenBodies, string(body))
		tokenHandler(w, r)
	}))
	t.Cleanup(tokenServer.Close)
	apiServer := httptest.NewServer(apiHandler)
	t.Cleanup(apiServer.Close)
	return NewClient(Settings{
		ClientID: "<client-id-placeholder>", ServiceAccount: "<service-account-placeholder>",
		AppPassword: "<app-password-placeholder>", APIURL: apiServer.URL,
		TokenURL: tokenServer.URL, Scopes: defaultScopes}), tokenBodies
}

func TestTokenExchangeHasNoClientSecret(t *testing.T) {
	var auth string
	client, tokenBodies := testClient(t, func(w http.ResponseWriter, r *http.Request) {
		auth = r.Header.Get("Authorization")
		io.WriteString(w, `[{"id":"UBL_2_1"}]`)
	})
	if _, err := client.Formats(context.Background()); err != nil {
		t.Fatal(err)
	}
	if strings.Contains((*tokenBodies)[0], "client_secret") {
		t.Fatal("token request must not contain a client secret")
	}
	// The x/oauth2 clientcredentials grant must produce exactly Hayai's
	// hybrid form: client_credentials + service-account username/password.
	form, err := url.ParseQuery((*tokenBodies)[0])
	if err != nil {
		t.Fatal(err)
	}
	want := url.Values{
		"grant_type": {"client_credentials"},
		"client_id":  {"<client-id-placeholder>"},
		"username":   {"<service-account-placeholder>"},
		"password":   {"<app-password-placeholder>"},
		"scope":      {defaultScopes},
	}
	if len(form) != len(want) {
		t.Fatalf("unexpected token form fields: %v", form)
	}
	for key, values := range want {
		if form.Get(key) != values[0] {
			t.Fatalf("token form %s = %q, want %q", key, form.Get(key), values[0])
		}
	}
	if auth != "Bearer test-jwt" {
		t.Fatalf("unexpected Authorization header %q", auth)
	}
}

func Test401RefreshesTokenExactlyOnce(t *testing.T) {
	apiCalls := 0
	client, tokenBodies := testClient(t, func(w http.ResponseWriter, r *http.Request) {
		apiCalls++
		if apiCalls == 1 {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		io.WriteString(w, `{}`)
	})
	if _, err := client.Detect(context.Background(), []byte("<Invoice/>")); err != nil {
		t.Fatal(err)
	}
	if apiCalls != 2 || len(*tokenBodies) != 2 {
		t.Fatalf("expected 2 api calls and 2 token exchanges, got %d/%d", apiCalls, len(*tokenBodies))
	}
}

func Test422DiagnosticsSurface(t *testing.T) {
	client, _ := testClient(t, func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(422)
		io.WriteString(w, `{"status":422,"errorCode":"VALIDATION_FAILED","message":"refused","diagnostics":[{"code":"LOSS_ATTACHMENT","severity":"ERROR"}]}`)
	})
	_, err := client.ConvertDetailed(context.Background(), []byte("<Invoice/>"), "UBL_2_1", true)
	hayaiErr, ok := err.(*Error)
	if !ok || hayaiErr.Status != 422 || len(hayaiErr.Diagnostics) != 1 ||
		!strings.Contains(string(hayaiErr.Diagnostics[0]), "LOSS_ATTACHMENT") {
		t.Fatalf("diagnostics not surfaced: %v", err)
	}
}

func TestTokenIsCachedAcrossCalls(t *testing.T) {
	client, tokenBodies := testClient(t, func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, `{}`)
	})
	for i := 0; i < 2; i++ {
		if _, err := client.Formats(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if len(*tokenBodies) != 1 {
		t.Fatalf("expected 1 token exchange for 2 calls, got %d", len(*tokenBodies))
	}
}

func TestTokenEndpointErrorSurfacesStatusAndBody(t *testing.T) {
	client, _ := testClientWithTokenHandler(t,
		func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, `{}`) },
		func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusUnauthorized)
			io.WriteString(w, `{"error":"invalid_client"}`)
		})
	_, err := client.Formats(context.Background())
	hayaiErr, ok := err.(*Error)
	if !ok || hayaiErr.Status != http.StatusUnauthorized ||
		!strings.Contains(hayaiErr.Body, "invalid_client") {
		t.Fatalf("token error not surfaced unchanged: %v", err)
	}
}
