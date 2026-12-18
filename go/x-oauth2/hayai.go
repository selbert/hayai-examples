// Package main is a Hayai machine client. The OAuth2 token exchange
// uses the ecosystem client golang.org/x/oauth2/clientcredentials; the
// document calls use the standard library. Authentication: the
// per-tenant service-account username and app password are exchanged
// for a short-lived Bearer JWT (OAuth2 client_credentials grant).
// There is deliberately no provider client secret and no raw
// X-Api-Key header; customers never receive one.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"

	"golang.org/x/oauth2"
	"golang.org/x/oauth2/clientcredentials"
)

const (
	defaultAPIURL   = "https://app.hayai.ch"
	defaultTokenURL = "https://auth.hayai.ch/application/o/token/"
	defaultScopes   = "hayai:detect hayai:validate hayai:parse hayai:convert"
)

type Settings struct {
	ClientID       string
	ServiceAccount string
	AppPassword    string // secret: inject from your secret store, never commit
	APIURL         string
	TokenURL       string
	Scopes         string
}

func SettingsFromEnv() (Settings, error) {
	var missing []string
	for _, name := range []string{"HAYAI_CLIENT_ID", "HAYAI_SERVICE_ACCOUNT", "HAYAI_APP_PASSWORD"} {
		if os.Getenv(name) == "" {
			missing = append(missing, name)
		}
	}
	if len(missing) > 0 { // fail closed at startup, not on the first document
		return Settings{}, fmt.Errorf("missing required environment variables: %s", strings.Join(missing, ", "))
	}
	// HAYAI_SCOPES is comma-separated in the shared example contract;
	// the token endpoint wants space-separated scopes.
	scopes := strings.Join(strings.Fields(strings.ReplaceAll(os.Getenv("HAYAI_SCOPES"), ",", " ")), " ")
	if scopes == "" {
		scopes = defaultScopes
	}
	apiURL := os.Getenv("HAYAI_API_URL")
	if apiURL == "" {
		apiURL = defaultAPIURL
	}
	tokenURL := os.Getenv("HAYAI_TOKEN_URL")
	if tokenURL == "" {
		tokenURL = defaultTokenURL
	}
	return Settings{
		ClientID: os.Getenv("HAYAI_CLIENT_ID"), ServiceAccount: os.Getenv("HAYAI_SERVICE_ACCOUNT"),
		AppPassword: os.Getenv("HAYAI_APP_PASSWORD"), APIURL: strings.TrimRight(apiURL, "/"),
		TokenURL: tokenURL, Scopes: scopes,
	}, nil
}

// Error is a non-2xx Hayai response, surfaced unchanged. 401/403 =
// authentication/scope, 413 = payload limits, 422 = strict validation
// refused the document; Diagnostics carries the structured entries
// (including LOSS_* warnings) and must never be swallowed.
type Error struct {
	Status      int
	Body        string
	ErrorCode   string
	Diagnostics []json.RawMessage
}

func (e *Error) Error() string {
	return fmt.Sprintf("hayai returned %d (%s): %.500s", e.Status, e.ErrorCode, e.Body)
}

type Client struct {
	settings Settings
	http     *http.Client
	oauth    *clientcredentials.Config

	mu        sync.Mutex
	token     string
	expiresAt time.Time
}

func NewClient(settings Settings) *Client {
	// One shared client: connection pooling and a hard timeout. It is
	// also handed to the OAuth2 client below, so token exchanges get
	// the same pooling and timeout. Tune Transport for your concurrency.
	return &Client{
		settings: settings,
		http:     &http.Client{Timeout: 30 * time.Second},
		oauth: &clientcredentials.Config{
			ClientID: settings.ClientID,
			// Deliberately empty: customers never receive a provider
			// client secret. With AuthStyleInParams the library omits
			// client_secret from the form entirely when it is empty
			// (verified by TestTokenExchangeHasNoClientSecret).
			ClientSecret: "",
			TokenURL:     settings.TokenURL,
			Scopes:       strings.Fields(settings.Scopes),
			// Hayai's hybrid grant: client_credentials plus the
			// per-tenant service account as username/password.
			EndpointParams: url.Values{
				"username": {settings.ServiceAccount},
				"password": {settings.AppPassword},
			},
			// Pin the style: the zero value would auto-detect by first
			// trying HTTP Basic client authentication, which Hayai
			// does not use.
			AuthStyle: oauth2.AuthStyleInParams,
		},
	}
}

func (c *Client) accessToken(ctx context.Context, forceRefresh bool) (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	// Cache until shortly before expiry; re-exchanging the app password
	// IS the refresh (this grant has no refresh token). The cache stays
	// ours rather than oauth2.ReuseTokenSource: that source cannot be
	// invalidated when Hayai answers 401, and it would treat a token
	// response without expires_in as never expiring.
	if !forceRefresh && c.token != "" && time.Now().Before(c.expiresAt.Add(-30*time.Second)) {
		return c.token, nil
	}
	// oauth2.HTTPClient in the context is how the library picks up our
	// shared client (pooling + 30 s timeout); the caller's context
	// still cancels the exchange.
	token, err := c.oauth.Token(context.WithValue(ctx, oauth2.HTTPClient, c.http))
	if err != nil {
		var retrieveErr *oauth2.RetrieveError
		if errors.As(err, &retrieveErr) && retrieveErr.Response != nil {
			// Surface the token endpoint's status/body unchanged,
			// like any other Hayai error.
			return "", &Error{Status: retrieveErr.Response.StatusCode, Body: string(retrieveErr.Body)}
		}
		return "", err
	}
	c.token = token.AccessToken
	c.expiresAt = token.Expiry
	if c.expiresAt.IsZero() { // no expires_in: assume a short life, never cache forever
		c.expiresAt = time.Now().Add(300 * time.Second)
	}
	return c.token, nil
}

// Response is Hayai's status/body/content-type, passed through unchanged
// so diagnostics reach your integration intact.
type Response struct {
	Status      int
	Body        []byte
	ContentType string
}

func (c *Client) request(ctx context.Context, method, path string, body []byte, contentType string) (*Response, error) {
	var resp *http.Response
	for attempt := 0; attempt < 2; attempt++ { // refresh once on 401, never loop
		token, err := c.accessToken(ctx, attempt == 1)
		if err != nil {
			return nil, err
		}
		req, err := http.NewRequestWithContext(ctx, method, c.settings.APIURL+path, bytes.NewReader(body))
		if err != nil {
			return nil, err
		}
		req.Header.Set("Authorization", "Bearer "+token)
		if contentType != "" {
			req.Header.Set("Content-Type", contentType)
		}
		resp, err = c.http.Do(req)
		if err != nil {
			return nil, err
		}
		if resp.StatusCode != http.StatusUnauthorized || attempt == 1 {
			break
		}
		resp.Body.Close()
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode >= 400 {
		hayaiErr := &Error{Status: resp.StatusCode, Body: string(data)}
		var parsed struct {
			ErrorCode   string            `json:"errorCode"`
			Diagnostics []json.RawMessage `json:"diagnostics"`
		}
		if json.Unmarshal(data, &parsed) == nil {
			hayaiErr.ErrorCode = parsed.ErrorCode
			hayaiErr.Diagnostics = parsed.Diagnostics
		}
		return nil, hayaiErr
	}
	return &Response{Status: resp.StatusCode, Body: data, ContentType: resp.Header.Get("Content-Type")}, nil
}

func (c *Client) Formats(ctx context.Context) (*Response, error) {
	return c.request(ctx, http.MethodGet, "/api/v1/documents/formats", nil, "")
}
func (c *Client) Detect(ctx context.Context, document []byte) (*Response, error) {
	return c.request(ctx, http.MethodPost, "/api/v1/documents/detect", document, "application/octet-stream")
}
func (c *Client) Validate(ctx context.Context, document []byte) (*Response, error) {
	return c.request(ctx, http.MethodPost, "/api/v1/documents/validate", document, "application/octet-stream")
}
func (c *Client) Parse(ctx context.Context, document []byte) (*Response, error) {
	return c.request(ctx, http.MethodPost, "/api/v1/documents/parse", document, "application/octet-stream")
}

// Preflight asks whether strict conversion would succeed, without converting.
func (c *Client) Preflight(ctx context.Context, document []byte, targetFormat string) (*Response, error) {
	body, _ := json.Marshal(map[string]any{"content": string(document), "targetFormat": targetFormat})
	return c.request(ctx, http.MethodPost, "/api/v1/documents/preflight", body, "application/json")
}

// ConvertDetailed keeps diagnostics/LOSS_* warnings visible. Strict is
// the default; best-effort (failOnValidationError=false) is an explicit
// opt-in and may be refused with 403 by deployments that lock it.
func (c *Client) ConvertDetailed(ctx context.Context, document []byte, targetFormat string, failOnValidationError bool) (*Response, error) {
	body, _ := json.Marshal(map[string]any{
		"content": string(document), "targetFormat": targetFormat,
		"failOnValidationError": failOnValidationError})
	return c.request(ctx, http.MethodPost, "/api/v1/documents/convert/detailed", body, "application/json")
}

// ConvertBatch sends one bounded batch; each item reports its own outcome.
func (c *Client) ConvertBatch(ctx context.Context, documents [][]byte, targetFormat string) (*Response, error) {
	items := make([]map[string]any, len(documents))
	for i, doc := range documents {
		items[i] = map[string]any{
			"clientReference": fmt.Sprintf("item-%d", i+1),
			"content":         string(doc), "targetFormat": targetFormat}
	}
	body, _ := json.Marshal(map[string]any{"items": items})
	return c.request(ctx, http.MethodPost, "/api/v1/documents/convert/batch", body, "application/json")
}
