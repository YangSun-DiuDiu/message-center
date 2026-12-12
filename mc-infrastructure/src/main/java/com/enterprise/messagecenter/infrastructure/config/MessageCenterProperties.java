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
    private Callback callback = new Callback();
    private Security security = new Security();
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
    public static class Callback {
        private List<Integer> retryLadder = List.of(30, 120, 600);
        private int connectTimeoutMs = 3000;
        private int readTimeoutMs = 5000;
        private int batchSize = 50;
        /**
         * 「投递中」超过该秒数仍未回写结果，视为进程崩溃，允许其它实例重新抢占。
         * 必须明显大于 readTimeoutMs，否则正常的慢回调会被误判卡死而重复投递。
         */
        private int stuckTimeoutSec = 120;
        /**
         * 回调报文 HMAC-SHA256 签名密钥。
         *
         * <p>单租户模式下不再有按接入方的 secret，改由这一个全局密钥签名，
         * 业务方据此验证回执确实来自平台。留空则不携带签名头（业务方无法验真），
         * 生产应显式配置。
         */
        private String signingSecret;
    }

    @Data
    public static class Security {
        /**
         * 单租户标识。写入 {@code t_message.app_key}，只用于溯源、统计与日志检索，
         * 不再参与任何鉴权判断。
         */
        private String tenantName = "default";
        /**
         * 全局来源 IP 白名单（IP 或 IPv4 CIDR，逗号分隔）。
         *
         * <p>平台已移除 AccessKey/AccessSecret 鉴权，这是对外接口仅剩的访问控制，
         * 生产强烈建议配置为实际调用方的网段。留空 = 不限制。
         */
        private String ipWhitelist = "";
        /** 全局 QPS 上限，0 = 不限 */
        private int qpsLimit = 0;
        /** 是否允许请求体里的 forceSend（绕过幂等与黑名单），默认关闭 */
        private boolean forceSendEnabled = false;
        /** 全局 MOCK：只渲染不真发，用于联调 */
        private boolean mockEnabled = false;
        /** 是否允许回调到内网地址（生产必须 false） */
        private boolean callbackAllowPrivateIp = false;
        /** callbackUrl 域名白名单，空表示不限制（仍受内网拦截约束） */
        private List<String> callbackDomainWhitelist = List.of();
        /**
         * 可信反向代理地址（IP 或 IPv4 CIDR，逗号分隔）。
         *
         * <p>只有 TCP 对端命中该列表时，才会采纳它带来的 {@code X-Forwarded-For}；
         * 解析时从右往左跳过可信代理，取第一个不可信地址作为真实客户端。
         *
         * <p>留空 = 谁都不信，只认 {@code getRemoteAddr()}。部署在 nginx/网关之后时
         * 必须把代理网段填进来，否则 IP 白名单看到的是代理地址，所有调用方都会被拒。
         */
        private List<String> trustedProxies = List.of();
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
