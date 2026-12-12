package com.enterprise.messagecenter.infrastructure.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 平台配置。启动期参数，运行期可变的配置（MOCK 开关、重试阶梯）在 t_sys_config。
 */
@Data
@ConfigurationProperties(prefix = "mc")
public class MessageCenterProperties {

    /** AES-256 主密钥（Base64 编码的 32 字节）。生产必须由环境变量 MC_MASTER_KEY 注入 */
    private String masterKey;

    /** 实例标识，写入 t_message.worker_id */
    private String instanceId = "mc-1";

    private Snowflake snowflake = new Snowflake();
    private Dispatch dispatch = new Dispatch();
    private Retry retry = new Retry();
    private Signature signature = new Signature();
    private Callback callback = new Callback();
    private Security security = new Security();
    private Debug debug = new Debug();
    private Admin admin = new Admin();

    @Data
    public static class Snowflake {
        private long workerId = 1L;
        private long datacenterId = 1L;
    }

    @Data
    public static class Dispatch {
        private int coreSize = 16;
        private int maxSize = 32;
        private int queueCapacity = 2000;
        /** 调度单次捞取条数 */
        private int scanBatch = 200;
        /** 调度扫描间隔（毫秒） */
        private long scanIntervalMs = 10000L;
        /** ACCEPTED 超过该秒数仍未发送则被调度补偿 */
        private int acceptedDelaySec = 30;
        /** SENDING 超过该秒数视为卡死 */
        private int stuckTimeoutSec = 60;
        /** 同步模式等待渠道的上限（毫秒） */
        private int syncTimeoutMs = 10000;
    }

    @Data
    public static class Retry {
        /** 默认重试阶梯（秒） */
        private List<Integer> defaultLadder = List.of(60, 300, 900);
        /** 最大重试次数 */
        private int maxRetry = 3;
    }

    @Data
    public static class Signature {
        /** 时间戳容差（秒） */
        private int timestampWindowSec = 300;
        /** nonce 缓存 TTL（秒） */
        private int nonceTtlSec = 300;
    }

    @Data
    public static class Callback {
        private List<Integer> retryLadder = List.of(30, 120, 600);
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 5000;
        private long scanIntervalMs = 10000L;
        private int batchSize = 50;
    }

    @Data
    public static class Security {
        /** 是否允许回调到内网地址（生产必须 false） */
        private boolean callbackAllowPrivateIp = false;
        /** callbackUrl 域名白名单，空表示不限制（仍受内网拦截约束） */
        private List<String> callbackDomainWhitelist = List.of();
    }

    @Data
    public static class Debug {
        /** 暴露 /api/v1/debug/sign-check，生产必须 false */
        private boolean signCheckEnabled = false;
    }

    @Data
    public static class Admin {
        /** JWT 签名密钥；留空时从 masterKey 派生 */
        private String jwtSecret;
        private int tokenTtlHours = 8;
        private int loginFailLimit = 5;
        private int loginLockMinutes = 15;
        /**
         * 首次启动且 t_admin_user 为空时创建的初始管理员密码。
         * 生产建议用环境变量 MC_ADMIN_PASSWORD 注入，首次登录后立即改密。
         */
        private String bootstrapPassword = "Admin@12345";
    }
}
