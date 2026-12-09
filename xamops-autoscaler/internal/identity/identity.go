// Package identity learns which AWS principal the automation agent runs as (design §3.4).
//
// The agent calls sts:GetCallerIdentity, which needs no IAM permission, once at start and then
// hourly, and caches the ARN. The heartbeat carries it as awsIdentityArn so XamOps can check that
// the pod got the cluster's write role and not, say, the node role. This is a configuration check:
// the automation key is the authentication. The installer waits for the "aws identity:" log line.
package identity

import (
	"context"
	"log"
	"sync"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	awsconfig "github.com/aws/aws-sdk-go-v2/config"
	"github.com/aws/aws-sdk-go-v2/service/sts"
)

// callerIdentity is the one STS call used, so tests can supply a fake.
type callerIdentity interface {
	GetCallerIdentity(ctx context.Context, in *sts.GetCallerIdentityInput, optFns ...func(*sts.Options)) (*sts.GetCallerIdentityOutput, error)
}

// Tracker holds the last ARN STS reported. The zero value is not usable; use New.
type Tracker struct {
	mu      sync.RWMutex
	arn     string
	client  callerIdentity
	timeout time.Duration
}

// New builds a Tracker from the default AWS config (Pod Identity, IRSA, or whatever the SDK finds).
// A config error leaves a Tracker that never learns an ARN, so the agent still runs.
func New(ctx context.Context, region string) *Tracker {
	var opts []func(*awsconfig.LoadOptions) error
	if region != "" {
		opts = append(opts, awsconfig.WithRegion(region))
	}
	cfg, err := awsconfig.LoadDefaultConfig(ctx, opts...)
	if err != nil {
		log.Printf("WARN: aws identity: cannot load AWS config: %v", err)
		return &Tracker{timeout: 10 * time.Second}
	}
	return newWithClient(sts.NewFromConfig(cfg))
}

func newWithClient(c callerIdentity) *Tracker {
	return &Tracker{client: c, timeout: 10 * time.Second}
}

// ARN is the cached identity, or "" before the first successful call.
func (t *Tracker) ARN() string {
	t.mu.RLock()
	defer t.mu.RUnlock()
	return t.arn
}

// Refresh asks STS once. On failure the cached value is kept and a WARN is logged.
func (t *Tracker) Refresh(ctx context.Context) {
	if t.client == nil {
		return
	}
	cctx, cancel := context.WithTimeout(ctx, t.timeout)
	defer cancel()
	out, err := t.client.GetCallerIdentity(cctx, &sts.GetCallerIdentityInput{})
	if err != nil {
		log.Printf("WARN: aws identity: sts:GetCallerIdentity failed (keeping %q): %v", t.ARN(), err)
		return
	}
	arn := aws.ToString(out.Arn)
	if arn == "" {
		return
	}
	t.mu.Lock()
	changed := arn != t.arn
	t.arn = arn
	t.mu.Unlock()
	if changed {
		log.Printf("aws identity: %s", arn)
	}
}

// Run refreshes now and then every interval until ctx ends.
func (t *Tracker) Run(ctx context.Context, interval time.Duration) {
	t.Refresh(ctx)
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			t.Refresh(ctx)
		}
	}
}
