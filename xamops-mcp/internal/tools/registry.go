package tools

import (
	"fmt"
	"strings"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/xamops/mcp/internal/audit"
	"github.com/xamops/mcp/internal/config"
	"github.com/xamops/mcp/internal/gateway"
)

// All returns every tool Spec across all groups, in group order.
func All() []Spec {
	var out []Spec
	out = append(out, sharedSpecs...)
	out = append(out, opsSpecs...)
	out = append(out, finopsSpecs...)
	out = append(out, secopsSpecs...)
	return out
}

// Enabled returns the Specs selected by cfg.Groups minus cfg.DisabledTools.
// An unknown name in DisabledTools is an error so a typo cannot silently
// leave a tool enabled.
func Enabled(cfg config.Config) ([]Spec, error) {
	groups := map[string]bool{}
	for _, g := range cfg.Groups {
		groups[g] = true
	}
	all := All()
	names := map[string]bool{}
	for _, s := range all {
		names[s.Name] = true
	}
	off := map[string]bool{}
	for _, n := range cfg.DisabledTools {
		if !names[n] {
			return nil, fmt.Errorf("XAMOPS_MCP_DISABLE_TOOLS: unknown tool %q", n)
		}
		off[n] = true
	}
	var out []Spec
	for _, s := range all {
		if groups[s.Group] && !off[s.Name] {
			out = append(out, s)
		}
	}
	return out, nil
}

// Register adds the enabled tools to the server.
func Register(server *mcp.Server, cfg config.Config, client *gateway.Client, aud *audit.Logger) error {
	specs, err := Enabled(cfg)
	if err != nil {
		return err
	}
	for _, s := range specs {
		server.AddTool(&mcp.Tool{
			Name:        s.Name,
			Description: s.Description,
			InputSchema: s.InputSchema(),
			Annotations: &mcp.ToolAnnotations{ReadOnlyHint: true, OpenWorldHint: boolPtr(false)},
		}, s.Handler(cfg, client, aud))
	}
	return nil
}

func boolPtr(b bool) *bool { return &b }

// Names lists the tool names of specs, for diagnostics.
func Names(specs []Spec) string {
	n := make([]string, len(specs))
	for i, s := range specs {
		n[i] = s.Name
	}
	return strings.Join(n, ",")
}
