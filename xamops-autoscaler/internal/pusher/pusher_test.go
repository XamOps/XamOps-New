package pusher

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

func heartbeatBody(t *testing.T, p *Pusher, srv *httptest.Server, got *map[string]interface{}) {
	t.Helper()
	if err := p.Heartbeat(); err != nil {
		t.Fatalf("Heartbeat: %v", err)
	}
	if *got == nil {
		t.Fatal("server saw no heartbeat")
	}
}

func newServer(t *testing.T, got *map[string]interface{}) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/v1/agent/heartbeat" {
			t.Errorf("path = %s", r.URL.Path)
		}
		m := map[string]interface{}{}
		_ = json.NewDecoder(r.Body).Decode(&m)
		*got = m
		w.WriteHeader(http.StatusOK)
	}))
	t.Cleanup(srv.Close)
	return srv
}

func TestHeartbeat_carriesTheAwsIdentityOnceKnown(t *testing.T) {
	var got map[string]interface{}
	srv := newServer(t, &got)
	p := New(srv.URL, "key", "c", "123456789012", 1, 0)
	arn := "arn:aws:sts::123456789012:assumed-role/r/s"
	p.SetIdentitySource(func() string { return arn })

	heartbeatBody(t, p, srv, &got)

	if got["awsIdentityArn"] != arn {
		t.Fatalf("awsIdentityArn = %v, want %s", got["awsIdentityArn"], arn)
	}
	if got["clusterName"] != "c" || got["cloudAccountId"] != "123456789012" {
		t.Fatalf("payload = %v", got)
	}
}

func TestHeartbeat_omitsTheFieldWhileUnknown(t *testing.T) {
	var got map[string]interface{}
	srv := newServer(t, &got)
	p := New(srv.URL, "key", "c", "123456789012", 1, 0)
	p.SetIdentitySource(func() string { return "" })

	heartbeatBody(t, p, srv, &got)

	if _, ok := got["awsIdentityArn"]; ok {
		t.Fatalf("awsIdentityArn present while unknown: %v", got)
	}
}
