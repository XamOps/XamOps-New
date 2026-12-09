package identity

import (
	"bytes"
	"context"
	"errors"
	"log"
	"strings"
	"testing"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/service/sts"
)

type fakeSTS struct {
	arns []string
	errs []error
	n    int
}

func (f *fakeSTS) GetCallerIdentity(ctx context.Context, in *sts.GetCallerIdentityInput, optFns ...func(*sts.Options)) (*sts.GetCallerIdentityOutput, error) {
	i := f.n
	f.n++
	if i < len(f.errs) && f.errs[i] != nil {
		return nil, f.errs[i]
	}
	return &sts.GetCallerIdentityOutput{Arn: aws.String(f.arns[i])}, nil
}

func captureLog(t *testing.T) *bytes.Buffer {
	t.Helper()
	var buf bytes.Buffer
	prev := log.Writer()
	log.SetOutput(&buf)
	t.Cleanup(func() { log.SetOutput(prev) })
	return &buf
}

func TestRefresh_cachesTheArn_andLogsTheLineTheInstallerWaitsFor(t *testing.T) {
	buf := captureLog(t)
	arn := "arn:aws:sts::123456789012:assumed-role/xamops-cluster-c-WriteRolePodId-X/eks-c-pod"
	tr := newWithClient(&fakeSTS{arns: []string{arn}})

	if tr.ARN() != "" {
		t.Fatalf("ARN before the first call = %q, want empty", tr.ARN())
	}
	tr.Refresh(context.Background())

	if tr.ARN() != arn {
		t.Fatalf("ARN = %q, want %q", tr.ARN(), arn)
	}
	if !strings.Contains(buf.String(), "aws identity: "+arn) {
		t.Fatalf("log %q lacks the 'aws identity:' line", buf.String())
	}
}

func TestRefresh_failureKeepsTheCachedArn(t *testing.T) {
	captureLog(t)
	arn := "arn:aws:sts::123456789012:assumed-role/r/s"
	tr := newWithClient(&fakeSTS{arns: []string{arn, ""}, errs: []error{nil, errors.New("throttled")}})

	tr.Refresh(context.Background())
	tr.Refresh(context.Background())

	if tr.ARN() != arn {
		t.Fatalf("ARN after a failed refresh = %q, want the cached %q", tr.ARN(), arn)
	}
}

func TestRefresh_unchangedArnIsLoggedOnce(t *testing.T) {
	buf := captureLog(t)
	arn := "arn:aws:sts::123456789012:assumed-role/r/s"
	tr := newWithClient(&fakeSTS{arns: []string{arn, arn}})

	tr.Refresh(context.Background())
	tr.Refresh(context.Background())

	if n := strings.Count(buf.String(), "aws identity: "); n != 1 {
		t.Fatalf("logged the identity %d times, want 1", n)
	}
}

func TestTrackerWithoutClient_isInert(t *testing.T) {
	tr := &Tracker{}
	tr.Refresh(context.Background())
	if tr.ARN() != "" {
		t.Fatalf("ARN = %q, want empty", tr.ARN())
	}
}
