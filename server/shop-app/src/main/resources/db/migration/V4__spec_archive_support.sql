-- V4: 商品规格分级删除归档时间字段（纯增量，零破坏）
ALTER TABLE product_spec
    ADD COLUMN archived_at DATETIME(3) NULL COMMENT '有历史订单商品的归档时间（UTC）' AFTER status;
