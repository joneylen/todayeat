package com.todayeat.account;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("todayeat.cloudrun")
public final class CloudRunProperties {
    private boolean openidLoginEnabled = false;
    private String expectedAppid = "";

    public boolean openidLoginEnabled() { return openidLoginEnabled; }
    public void setOpenidLoginEnabled(boolean openidLoginEnabled) { this.openidLoginEnabled = openidLoginEnabled; }

    public String expectedAppid() { return expectedAppid; }
    public void setExpectedAppid(String expectedAppid) {
        this.expectedAppid = expectedAppid == null ? "" : expectedAppid.strip();
    }
}
