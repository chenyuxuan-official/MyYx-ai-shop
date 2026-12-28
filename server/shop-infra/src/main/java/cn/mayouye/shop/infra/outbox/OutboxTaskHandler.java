package cn.mayouye.shop.infra.outbox;

import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;

public interface OutboxTaskHandler {

    boolean supports(String taskType);

    void handle(OutboxTaskEntity task);
}
