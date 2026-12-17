// Demo endpoints proxying to Hayai. No auth of their own: local example
// only, anyone who can reach them can spend your Hayai quota.
package main

import (
	"errors"
	"io"
	"log"
	"net/http"
	"strconv"
)

func main() {
	settings, err := SettingsFromEnv()
	if err != nil {
		log.Fatal(err)
	}
	hayai := NewClient(settings)

	proxy := func(call func([]byte, *http.Request) (*Response, error)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			body, _ := io.ReadAll(r.Body)
			resp, err := call(body, r)
			if err != nil {
				var hayaiErr *Error
				if errors.As(err, &hayaiErr) {
					// Status and diagnostics pass through unchanged:
					// a 422 is information, not a generic failure.
					w.Header().Set("Content-Type", "application/json")
					w.WriteHeader(hayaiErr.Status)
					io.WriteString(w, hayaiErr.Body)
					return
				}
				http.Error(w, err.Error(), http.StatusBadGateway)
				return
			}
			if resp.ContentType != "" {
				w.Header().Set("Content-Type", resp.ContentType)
			}
			w.WriteHeader(resp.Status)
			w.Write(resp.Body)
		}
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /example/formats", proxy(func(_ []byte, r *http.Request) (*Response, error) {
		return hayai.Formats(r.Context())
	}))
	mux.HandleFunc("POST /example/detect", proxy(func(b []byte, r *http.Request) (*Response, error) {
		return hayai.Detect(r.Context(), b)
	}))
	mux.HandleFunc("POST /example/validate", proxy(func(b []byte, r *http.Request) (*Response, error) {
		return hayai.Validate(r.Context(), b)
	}))
	mux.HandleFunc("POST /example/parse", proxy(func(b []byte, r *http.Request) (*Response, error) {
		return hayai.Parse(r.Context(), b)
	}))
	mux.HandleFunc("POST /example/preflight", proxy(func(b []byte, r *http.Request) (*Response, error) {
		return hayai.Preflight(r.Context(), b, r.URL.Query().Get("targetFormat"))
	}))
	mux.HandleFunc("POST /example/convert", proxy(func(b []byte, r *http.Request) (*Response, error) {
		strict := true
		if v := r.URL.Query().Get("failOnValidationError"); v != "" {
			parsed, err := strconv.ParseBool(v)
			if err != nil {
				return nil, &Error{Status: 400, Body: `{"errorCode":"BAD_REQUEST","message":"failOnValidationError must be true or false"}`}
			}
			strict = parsed
		}
		return hayai.ConvertDetailed(r.Context(), b, r.URL.Query().Get("targetFormat"), strict)
	}))

	log.Println("listening on :8080")
	log.Fatal(http.ListenAndServe(":8080", mux))
}
