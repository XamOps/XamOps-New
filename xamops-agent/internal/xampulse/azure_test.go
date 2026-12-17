package xampulse

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const (
	testVM  = "0a1b2c3d-0000-4000-8000-00000000abcd"
	testSub = "11111111-2222-4333-8444-555555555555"
)

// proofFor stands in for an attested document's signature: base64 bytes with the signed JSON inside, as in the real
// PKCS#7 (the agent only reads the nonce out of it; the server checks the signature).
func proofFor(nonce string) string {
	content := `{"licenseType":"","nonce":"` + nonce + `","plan":{"name":"","product":"","publisher":""},"sku":"server",` +
		`"subscriptionId":"` + testSub + `","timeStamp":{"createdOn":"12/17/26 10:00:00 -0000","expiresOn":"12/17/26 16:00:00 -0000"},` +
		`"vmId":"` + testVM + `"}`
	der := append([]byte{0x30, 0x82, 0x0a, 0x00, 0x06, 0x09, 0x2a, 0x86, 0x48}, []byte(content)...)
	der = append(der, 0x31, 0x82, 0x01, 0x00)
	return base64.StdEncoding.EncodeToString(der)
}

// fakeAzure is the Azure metadata service: compute metadata and attested documents, only with "Metadata: true".
// stale makes the first n documents carry an earlier nonce, as a cached document would.
type fakeAzure struct {
	t      *testing.T
	stale  int32
	served atomic.Int32
	status int // when set, the attested document answers with it
}

func (f *fakeAzure) handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Metadata") != "true" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		switch r.URL.Path {
		case "/metadata/instance/compute":
			_ = json.NewEncoder(w).Encode(AzureInstance{VMID: testVM, SubscriptionID: testSub, Location: "centralindia",
				Name: "xp-web-1", VMSize: "Standard_B2s", OSType: "Linux", ResourceGroup: "xp-rg"})
		case "/metadata/attested/document":
			if f.status != 0 {
				w.WriteHeader(f.status)
				return
			}
			nonce := r.URL.Query().Get("nonce")
			if f.served.Add(1) <= f.stale {
				nonce = "00000000000000000000000000000000"
			}
			_ = json.NewEncoder(w).Encode(map[string]string{"encoding": "pkcs7", "signature": proofFor(nonce)})
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	})
}

// awsMustNotBeAsked fails the test if enrolment on Azure touches EC2's metadata service.
type awsMustNotBeAsked struct{ t *testing.T }

func (a awsMustNotBeAsked) Identity(context.Context) (InstanceIdentity, error) {
	a.t.Error("an Azure VM asked EC2's metadata service for its identity")
	return InstanceIdentity{}, errors.New("not EC2")
}
func (a awsMustNotBeAsked) RoleCredentials(context.Context) (Credentials, error) {
	a.t.Error("an Azure VM asked EC2's metadata service for credentials")
	return Credentials{}, errors.New("not EC2")
}

type azureServer struct {
	srv        *httptest.Server
	challenges []EnrollChallengeRequest
	enrols     []map[string]any
	nonces     []string
	status     int
}

func newAzureServer(t *testing.T, status int) *azureServer {
	s := &azureServer{status: status}
	var n atomic.Int32
	s.srv = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/v1/agent/xampulse/enroll/challenge":
			var c EnrollChallengeRequest
			_ = json.NewDecoder(r.Body).Decode(&c)
			s.challenges = append(s.challenges, c)
			nonce := strings.Repeat(string(rune('a'+n.Add(1))), 32)
			s.nonces = append(s.nonces, nonce)
			_ = json.NewEncoder(w).Encode(EnrollChallengeResponse{Nonce: nonce, ExpiresInSec: 60})
		case "/api/v1/agent/xampulse/enroll":
			var raw map[string]any
			_ = json.NewDecoder(r.Body).Decode(&raw)
			s.enrols = append(s.enrols, raw)
			if s.status != http.StatusOK {
				w.WriteHeader(s.status)
				return
			}
			_ = json.NewEncoder(w).Encode(EnrollResponse{AccessToken: "acc", RefreshToken: "ref", ExpiresAt: "2030-01-01T00:00:00Z",
				Config: AgentConfig{ConfigVersion: 1, Level: "T1", GatewayURL: "https://g.example.com/xampulse-ingest"}})
		default:
			http.NotFound(w, r)
		}
	}))
	return s
}

func azureEnroller(t *testing.T, server string, md *fakeAzure, slept *[]time.Duration) *Enroller {
	az := httptest.NewServer(md.handler())
	t.Cleanup(az.Close)
	return &Enroller{ServerURL: server, Cloud: CloudAzure, IMDS: awsMustNotBeAsked{t}, Azure: &AzureIMDS{BaseURL: az.URL},
		AgentVersion: "1.9.0", Sleep: noSleep(slept), MaxWait: time.Minute}
}

func TestDetectCloudReadsTheChassisAssetTag(t *testing.T) {
	dir := t.TempDir()
	tag := filepath.Join(dir, "chassis_asset_tag")
	if err := os.WriteFile(tag, []byte(AzureAssetTag+"\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if DetectCloud(tag) != CloudAzure {
		t.Fatal("Azure's asset tag means Azure")
	}
	if err := os.WriteFile(tag, []byte("Amazon EC2\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if DetectCloud(tag) != CloudAWS {
		t.Fatal("any other tag is AWS, as before")
	}
	if DetectCloud(filepath.Join(dir, "missing")) != CloudAWS {
		t.Fatal("no tag file (an older kernel, a container) is AWS, as before")
	}
}

func TestAzureEnrolmentSendsTheAttestedDocumentAndNoAwsProof(t *testing.T) {
	s := newAzureServer(t, http.StatusOK)
	defer s.srv.Close()
	var slept []time.Duration
	res, err := azureEnroller(t, s.srv.URL, &fakeAzure{t: t}, &slept).Enroll(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if res.AccessToken != "acc" {
		t.Fatalf("result %+v", res)
	}
	if len(s.challenges) != 1 || s.challenges[0].Provider != "azure" || s.challenges[0].Region != "" {
		t.Fatalf("the challenge says azure and no AWS region: %+v", s.challenges)
	}
	got := s.enrols[0]
	if got["provider"] != "azure" || got["nonce"] != s.nonces[0] || got["region"] != "centralindia" || got["agentVersion"] != "1.9.0" {
		t.Fatalf("enrol body %v", got)
	}
	if _, has := got["stsRequest"]; has {
		t.Fatal("no AWS proof is sent from Azure")
	}
	if n, ok := attestedNonce(got["attestation"].(string)); !ok || n != s.nonces[0] {
		t.Fatalf("the attested document is for this challenge's nonce, got %q", n)
	}
	if len(slept) != 0 {
		t.Fatalf("no waiting on the happy path: %v", slept)
	}
}

func TestAzureEnrolmentAsksAgainWhenTheMetadataServiceHandsBackACachedDocument(t *testing.T) {
	s := newAzureServer(t, http.StatusOK)
	defer s.srv.Close()
	var slept []time.Duration
	md := &fakeAzure{t: t, stale: 2}
	if _, err := azureEnroller(t, s.srv.URL, md, &slept).Enroll(context.Background()); err != nil {
		t.Fatal(err)
	}
	if len(s.challenges) != 1 || md.served.Load() != 3 {
		t.Fatalf("asked the same nonce three times within one challenge: challenges %d documents %d", len(s.challenges), md.served.Load())
	}
	if n, _ := attestedNonce(s.enrols[0]["attestation"].(string)); n != s.nonces[0] {
		t.Fatal("only a document for the asked nonce is sent")
	}
	if len(slept) != 2 || slept[0] != attestPause {
		t.Fatalf("waited %v", slept)
	}
}

func TestAzureEnrolmentNeverSendsADocumentForAnEarlierNonce(t *testing.T) {
	s := newAzureServer(t, http.StatusOK)
	defer s.srv.Close()
	var slept []time.Duration
	e := azureEnroller(t, s.srv.URL, &fakeAzure{t: t, stale: 1000}, &slept)
	_, _, _, err := e.once(context.Background())
	if err == nil || !strings.Contains(err.Error(), "earlier nonce") {
		t.Fatalf("want a cached-document error, got %v", err)
	}
	if len(s.enrols) != 0 {
		t.Fatal("nothing was sent")
	}
}

func TestAzureEnrolmentRetriesAThrottledMetadataServiceAndStopsOn403(t *testing.T) {
	s := newAzureServer(t, http.StatusOK)
	defer s.srv.Close()
	var slept []time.Duration
	e := azureEnroller(t, s.srv.URL, &fakeAzure{t: t, status: http.StatusTooManyRequests}, &slept)
	e.MaxWait = 10 * time.Second
	if _, err := e.Enroll(context.Background()); !errors.Is(err, ErrEnrollTimeout) || !strings.Contains(err.Error(), "429") {
		t.Fatalf("a throttled metadata service is retried until the budget runs out, got %v", err)
	}
	if len(slept) == 0 {
		t.Fatal("retried with backoff")
	}

	refused := newAzureServer(t, http.StatusForbidden)
	defer refused.srv.Close()
	slept = nil
	_, err := azureEnroller(t, refused.srv.URL, &fakeAzure{t: t}, &slept).Enroll(context.Background())
	if !errors.Is(err, ErrNotInScope) || len(refused.enrols) != 1 {
		t.Fatalf("403 stops at once: %v after %d calls", err, len(refused.enrols))
	}
}

func TestAzureMetadataRequestsCarryTheHeaderAndSkipAnyProxy(t *testing.T) {
	md := &fakeAzure{t: t}
	az := httptest.NewServer(md.handler())
	defer az.Close()
	in, err := (&AzureIMDS{BaseURL: az.URL}).Instance(context.Background())
	if err != nil || in.VMID != testVM || in.Location != "centralindia" {
		t.Fatalf("%+v %v", in, err)
	}
	tr, ok := (&AzureIMDS{}).client().Transport.(*http.Transport)
	if !ok || tr.Proxy != nil {
		t.Fatal("the metadata service must never be reached through a proxy")
	}
}

func TestAttestedNonceIsReadFromTheSignedJson(t *testing.T) {
	if n, ok := attestedNonce(proofFor("0123456789abcdef0123456789abcdef")); !ok || n != "0123456789abcdef0123456789abcdef" {
		t.Fatalf("%q %v", n, ok)
	}
	wrapped := proofFor("1234567890")
	wrapped = wrapped[:20] + "\n" + wrapped[20:]
	if n, ok := attestedNonce(wrapped); !ok || n != "1234567890" {
		t.Fatal("line breaks in the base64 are ignored")
	}
	for _, bad := range []string{"", "not base64!", base64.StdEncoding.EncodeToString([]byte("no json here"))} {
		if _, ok := attestedNonce(bad); ok {
			t.Fatalf("%q has no nonce", bad)
		}
	}
}

func TestAnAgentOnAzureRendersAzureResourceDetectionAndScheduledEvents(t *testing.T) {
	opts := testOpts
	opts.Azure = true
	got, err := RenderCollectorConfig(fullConfig(t, "T1"), opts)
	if err != nil {
		t.Fatal(err)
	}
	golden := filepath.Join("testdata", "linux-t1-azure.golden.yaml")
	if os.Getenv("UPDATE_GOLDEN") == "1" {
		if err := os.WriteFile(golden, got, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	want, err := os.ReadFile(golden)
	if err != nil {
		t.Fatalf("missing golden %s (run with UPDATE_GOLDEN=1): %v", golden, err)
	}
	if string(want) != string(got) {
		t.Errorf("rendered config differs from %s (run with UPDATE_GOLDEN=1 and review the diff)", golden)
	}
	out := string(got)
	if !strings.Contains(out, "detectors: [azure]") || strings.Contains(out, "detectors: [ec2]") {
		t.Fatal("resource attributes come from Azure's metadata service, never EC2's")
	}
	if !strings.Contains(out, "azure_events: true") || !strings.Contains(out, "imds: false") {
		t.Fatal("the receiver reads Azure Scheduled Events instead of EC2's notices")
	}
}

func TestAgentDetectsTheCloudOnce(t *testing.T) {
	dir := t.TempDir()
	tag := filepath.Join(dir, "tag")
	if err := os.WriteFile(tag, []byte(AzureAssetTag), 0o644); err != nil {
		t.Fatal(err)
	}
	a := &Agent{AssetTagPath: tag, Azure: &AzureIMDS{}}
	if a.cloud() != CloudAzure {
		t.Fatal("detected")
	}
	_ = os.Remove(tag)
	if a.cloud() != CloudAzure {
		t.Fatal("kept for the life of the process")
	}
}

func TestAnAgentWithoutAnAzureClientIsAnEc2AgentEvenOnAnAzureHost(t *testing.T) {
	tag := filepath.Join(t.TempDir(), "tag")
	if err := os.WriteFile(tag, []byte(AzureAssetTag), 0o644); err != nil {
		t.Fatal(err)
	}
	a := &Agent{AssetTagPath: tag, IMDS: fakeIMDS{}}
	if a.cloud() != CloudAWS {
		t.Fatal("with only EC2's metadata client the agent proves an EC2 identity, as before")
	}
}
