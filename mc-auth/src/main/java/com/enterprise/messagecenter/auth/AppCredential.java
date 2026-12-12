package com.enterprise.messagecenter.auth;

/**
 * 接入方凭证快照（内存态）。
 */
public class AppCredential {

    private final String appKey;
    private final String appSecret;
    private final String appSecretPrev;
    private final long secretPrevExpireAt;
    private final boolean enabled;
    private final String ipWhitelist;
    private final boolean forceSendEnabled;
    private final boolean mockEnabled;
    private final int qpsLimit;
    private final boolean recordRejectLog;

    public AppCredential(String appKey, String appSecret, String appSecretPrev, long secretPrevExpireAt,
                         boolean enabled, String ipWhitelist, boolean forceSendEnabled,
                         boolean mockEnabled, int qpsLimit, boolean recordRejectLog) {
        this.appKey = appKey;
        this.appSecret = appSecret;
        this.appSecretPrev = appSecretPrev;
        this.secretPrevExpireAt = secretPrevExpireAt;
        this.enabled = enabled;
        this.ipWhitelist = ipWhitelist;
        this.forceSendEnabled = forceSendEnabled;
        this.mockEnabled = mockEnabled;
        this.qpsLimit = qpsLimit;
        this.recordRejectLog = recordRejectLog;
    }

    public String getAppKey() {
        return appKey;
    }

    public String getAppSecret() {
        return appSecret;
    }

    /** 轮换过渡期内旧密钥仍有效 */
    public String getEffectivePrevSecret() {
        if (appSecretPrev == null || appSecretPrev.isBlank()) {
            return null;
        }
        if (secretPrevExpireAt > 0 && System.currentTimeMillis() > secretPrevExpireAt) {
            return null;
        }
        return appSecretPrev;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getIpWhitelist() {
        return ipWhitelist;
    }

    public boolean isForceSendEnabled() {
        return forceSendEnabled;
    }

    public boolean isMockEnabled() {
        return mockEnabled;
    }

    public int getQpsLimit() {
        return qpsLimit;
    }

    public boolean isRecordRejectLog() {
        return recordRejectLog;
    }
}
