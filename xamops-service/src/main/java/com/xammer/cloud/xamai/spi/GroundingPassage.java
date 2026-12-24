package com.xammer.cloud.xamai.spi;

/**
 * One searchable passage: a section of a playbook or runbook.
 *
 * @param source stable reference to where the passage lives, e.g. {@code docs/xamai/playbooks/x.md#risks}
 */
public record GroundingPassage(String title, String section, String content, String source) {}
