package cn.tolim.pudans.core.ai.gateway;

import cn.tolim.pudans.infra.exception.ApiException;
import java.time.Duration;
import org.springframework.http.HttpStatus;

// 保留供应商 HTTP 错误响应中的 Retry-After，供任务层按供应商要求退避。
public class ProviderHttpException extends ApiException {

    private final Duration retryAfter;

    public ProviderHttpException(
            HttpStatus status, String code, String reason, Duration retryAfter, Throwable cause) {
        super(status, code, reason, cause);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
