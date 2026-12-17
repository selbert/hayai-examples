package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// Mock-HTTP tests: no live Hayai, no real credentials (placeholders only).
func testClient(t *testing.T, apiHandler http.HandlerFunc) (*Client, *[]string) {
	t.Helper()
	tokenBodies := &[]string{}
	tokenServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		*tokenBodies = append(*tokenBodies, string(body))
		json.NewEncoder(w).Encode(map[string]any{"access_token": "test-jwt", "expires_in": 300})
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
