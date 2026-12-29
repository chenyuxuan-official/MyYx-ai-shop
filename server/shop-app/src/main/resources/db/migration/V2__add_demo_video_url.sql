-- V2: 商品规格与订单快照新增代充/兑换演示视频外部跳转链接（纯增量，零破坏）
ALTER TABLE product_spec
    ADD COLUMN demo_video_url VARCHAR(512) NOT NULL DEFAULT '' COMMENT '代充/兑换演示视频外部跳转链接' AFTER redeem_guide;

ALTER TABLE shop_order
    ADD COLUMN demo_video_url_snapshot VARCHAR(512) NOT NULL DEFAULT '' COMMENT '下单时快照：演示视频外部跳转链接' AFTER redeem_guide_snapshot;
