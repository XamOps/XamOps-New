// Command xamops-mcp serves a read-only MCP server for XamOps over stdio.
// stdout carries protocol frames only; logs and audit go to stderr or a file.
package main

import (
	"context"
	"fmt"
	"log"
	"os"
	"os/signal"
	"syscall"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/xamops/mcp/internal/audit"
	"github.com/xamops/mcp/internal/config"
	"github.com/xamops/mcp/internal/gateway"
	"github.com/xamops/mcp/internal/tools"
)

// version is overridable with -ldflags "-X main.version=...".
var version = "dev"

func main() {
	log.SetOutput(os.Stderr)
	log.SetFlags(log.LstdFlags)
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "xamops-mcp:", err)
		os.Exit(1)
	}
}

func run() error {
	cfg, err := config.Load(os.Getenv, os.Args[1:])
	if err != nil {
		return err
	}
	aud, closer, err := audit.Open(cfg.AuditFile)
	if err != nil {
		return fmt.Errorf("open audit file: %w", err)
	}
	defer closer.Close()
	client := gateway.New(cfg)

	server := mcp.NewServer(&mcp.Implementation{Name: "xamops-mcp", Version: version}, nil)
	// Tool registration is added by the tools package (FEAT-002); client and aud are wired there.
	if err := tools.Register(server, cfg, client, aud); err != nil {
		return err
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	log.Printf("xamops-mcp %s starting (base=%s groups=%v)", version, cfg.BaseURL, cfg.Groups)
	if err := server.Run(ctx, &mcp.StdioTransport{}); err != nil && ctx.Err() == nil {
		return err
	}
	return nil
}
