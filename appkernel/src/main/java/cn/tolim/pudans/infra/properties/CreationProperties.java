package cn.tolim.pudans.infra.properties;

import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Data
@Validated
@ConfigurationProperties(prefix = "pudans.creation")
public class CreationProperties {

    @Min(1)
    private int workerConcurrency = 30;

    @Min(1)
    private int maxActiveTasksPerUser = 10;

    @Min(1)
    private int recoveryLimit = 200;

    @Min(1)
    private int retryPromoteBatchSize = 100;
}
