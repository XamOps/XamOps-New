package com.xammer.cloud.xamai.spi;

/** Result of one safety screen. {@code attackDetected} true means the text must not reach the model. */
public record SafetyVerdict(boolean attackDetected) {

    public static final SafetyVerdict CLEAN = new SafetyVerdict(false);
    public static final SafetyVerdict ATTACK = new SafetyVerdict(true);
}
