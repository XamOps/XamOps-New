package xampulse

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strings"
	"time"
)

// Cloud is where the agent runs. It decides how the agent proves who it is.
type Cloud string

const (
	CloudAWS   Cloud = "aws"
	CloudAzure Cloud = "azure"
)

// ProviderAzure is what an Azure agent sends as "provider" to the challenge and enrol calls.
const ProviderAzure = "azure"

// AzureAssetTag is the chassis asset tag every Azure VM reports; Microsoft documents it for telling Azure VMs apart.
const AzureAssetTag = "7783-7084-3265-9085-8269-3286-77"

// DMIAssetTagPath is where Linux shows the chassis asset tag.
const DMIAssetTagPath = "/sys/class/dmi/id/chassis_asset_tag"

const azureAPIVersion = "2021-02-01"

// DetectCloud says Azure when the chassis asset tag is Azure's (a local file read, no network), and AWS otherwise,
// as every agent before Azure assumed. An EC2 server therefore behaves exactly as before, and an Azure VM never calls
// AWS's metadata paths.
func DetectCloud(assetTagPath string) Cloud {
	b, err := os.ReadFile(assetTagPath)
	if err == nil && strings.TrimSpace(string(b)) == AzureAssetTag {
		return CloudAzure
	}
	return CloudAWS
}

// AzureInstance is what the Azure metadata service says about this VM. It is not signed: the server uses it for
// nothing but a hint, and reads the VM's location from Azure itself.
type AzureInstance struct {
	VMID           string `json:"vmId"`
	SubscriptionID string `json:"subscriptionId"`
	Location       string `json:"location"`
	Name           string `json:"name"`
	VMSize         string `json:"vmSize"`
	OSType         string `json:"osType"`
	ResourceGroup  string `json:"resourceGroupName"`
}

// AzureMetadata is what enrolment needs from the Azure metadata service (the real type is *AzureIMDS).
type AzureMetadata interface {
	Instance(ctx context.Context) (AzureInstance, error)
	// AttestedDocument returns the "signature" of the VM's attested document for this nonce: base64 PKCS#7, signed
	// by Microsoft, holding the nonce, vmId and subscriptionId.
	AttestedDocument(ctx context.Context, nonce string) (string, error)
}

// AzureIMDS talks to the Azure Instance Metadata Service. Every request carries "Metadata: true" and never goes
// through a proxy (Microsoft requires both). The service allows 5 requests a second per VM; enrolment makes three.
type AzureIMDS struct {
	BaseURL string // default http://169.254.169.254
	HTTP    *http.Client
}

func (m *AzureIMDS) base() string {
	if m.BaseURL == "" {
		return "http://169.254.169.254"
	}
	return strings.TrimRight(m.BaseURL, "/")
}

func (m *AzureIMDS) client() *http.Client {
	if m.HTTP != nil {
		return m.HTTP
	}
	return &http.Client{
		Timeout:       5 * time.Second,
		Transport:     &http.Transport{Proxy: nil},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
}

func (m *AzureIMDS) get(ctx context.Context, pathAndQuery string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, m.base()+pathAndQuery, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Metadata", "true")
	resp, err := m.client().Do(req)
	if err != nil {
		return nil, fmt.Errorf("azure metadata: %w", err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
	if err != nil {
		return nil, err
	}
	switch resp.StatusCode {
	case http.StatusOK:
		return body, nil
	case http.StatusTooManyRequests:
		return nil, errors.New("azure metadata: too many requests (429)")
	default:
		return nil, fmt.Errorf("azure metadata %s: status %d", strings.SplitN(pathAndQuery, "?", 2)[0], resp.StatusCode)
	}
}

// Instance reads the VM's compute metadata.
func (m *AzureIMDS) Instance(ctx context.Context) (AzureInstance, error) {
	b, err := m.get(ctx, "/metadata/instance/compute?api-version="+azureAPIVersion)
	if err != nil {
		return AzureInstance{}, err
	}
	var in AzureInstance
	if err := json.Unmarshal(b, &in); err != nil {
		return AzureInstance{}, fmt.Errorf("azure metadata: %w", err)
	}
	if in.VMID == "" || in.SubscriptionID == "" {
		return AzureInstance{}, errors.New("azure metadata: incomplete compute document")
	}
	return in, nil
}

// AttestedDocument fetches the attested document signed for nonce.
func (m *AzureIMDS) AttestedDocument(ctx context.Context, nonce string) (string, error) {
	b, err := m.get(ctx, "/metadata/attested/document?api-version="+azureAPIVersion+"&nonce="+url.QueryEscape(nonce))
	if err != nil {
		return "", err
	}
	var doc struct {
		Encoding  string `json:"encoding"`
		Signature string `json:"signature"`
	}
	if err := json.Unmarshal(b, &doc); err != nil {
		return "", fmt.Errorf("azure attested document: %w", err)
	}
	if doc.Signature == "" || !strings.EqualFold(doc.Encoding, "pkcs7") {
		return "", errors.New("azure attested document: no PKCS#7 signature")
	}
	return doc.Signature, nil
}

var signedNonce = regexp.MustCompile(`"nonce"\s*:\s*"([^"]*)"`)

// attestedNonce reads the nonce from the signed JSON inside an attested document. It checks nothing: the server
// verifies the signature. The agent only needs the nonce to spot a cached document signed for an earlier one, so it
// finds the JSON in the PKCS#7 bytes instead of parsing the envelope (which may be BER, not DER). ok is false when
// no nonce is found; the document is then sent as it is and the server decides.
func attestedNonce(signature string) (nonce string, ok bool) {
	der, err := base64.StdEncoding.DecodeString(strings.Join(strings.Fields(signature), ""))
	if err != nil {
		return "", false
	}
	m := signedNonce.FindSubmatch(der)
	if m == nil {
		return "", false
	}
	return string(m[1]), true
}
