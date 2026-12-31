import { Link } from '../lib/router';

export type LegalDocType = 'terms' | 'privacy' | 'refund';

interface LegalPageProps {
  type: LegalDocType;
  siteName: string;
}

export function LegalPage({ type, siteName }: LegalPageProps) {
  return (
    <section className="store-card store-card--narrow">
      <div className="store-legal-tabs" role="navigation" aria-label="政策条款导航">
        <Link
          to="/legal/terms"
          className={`store-pill-tab ${type === 'terms' ? 'is-active' : ''}`}
        >
          服务条款
        </Link>
        <Link
          to="/legal/privacy"
          className={`store-pill-tab ${type === 'privacy' ? 'is-active' : ''}`}
        >
          隐私政策
        </Link>
        <Link
          to="/legal/refund"
          className={`store-pill-tab ${type === 'refund' ? 'is-active' : ''}`}
        >
          退款说明
        </Link>
      </div>

      {type === 'terms' ? (
        <article className="store-prose">
          <h2>服务条款</h2>
          <p>
            欢迎使用「{siteName}」数字商品与 AI 会员充值服务。您在下单前请仔细阅读以下说明：
          </p>
          <h3>1. 服务内容与下单方式</h3>
          <ul>
            <li>本店提供数字会员卡密自动发货及部分规格的人工代充服务，单笔订单默认购买 1 件。</li>
            <li>下单无需注册账号，仅需准确填写收货邮箱；付款成功后系统将自动发货并同步发送备份邮件。</li>
          </ul>
          <h3>2. 使用规范</h3>
          <ul>
            <li>请您在下单前确认所选规格与目标账号的使用条件相符，并按页面指引完成兑换或配合代充。</li>
            <li>请妥善保管已领取的卡密与订单号，切勿泄露给他人，避免造成资产损失。</li>
          </ul>
          <h3>3. 异常处理</h3>
          <p>
            如遇支付到账延迟、库存临时补货或兑换疑问，请切勿重复付款，及时携带订单号联系页面底部客服。
          </p>
        </article>
      ) : null}

      {type === 'privacy' ? (
        <article className="store-prose">
          <h2>隐私政策</h2>
          <p>「{siteName}」高度重视您的个人隐私与信息安全，我们承诺最小化收集并严格保护您的数据：</p>
          <h3>1. 信息收集范围</h3>
          <ul>
            <li>收货邮箱：仅用于发送订单号、发货备份通知以及跨设备找回订单时的验证码核验。</li>
            <li>代充必要资料：仅在您主动选择人工代充规格时按需填写，且仅用于完成本次代充服务。</li>
          </ul>
          <h3>2. 敏感资料保护与清理</h3>
          <ul>
            <li>您提交的敏感账号资料将全程加密存储与保护，绝不向任何无关第三方共享或出售。</li>
            <li>人工代充服务完成后，您可随时联系客服或由店主对已完成的敏感资料执行安全清理。</li>
          </ul>
          <h3>3. 订单访问保护</h3>
          <p>
            本机近期订单仅在当前浏览器会话有效期内展示；更换设备时须通过收货邮箱 6 位一次性验证码核验身份。
          </p>
        </article>
      ) : null}

      {type === 'refund' ? (
        <article className="store-prose store-refund-doc">
          <h2>退款说明</h2>
          <p className="store-refund-lead">
            数字虚拟商品具有即时交付与不可回收的特殊属性。为保障交易公平与售后效率，请在下单前仔细阅读以下退款与质保条款：
          </p>

          <div className="store-refund-sections">
            {/* ① 支持全额退款 / 优先补发 */}
            <section className="store-refund-card store-refund-card--ok" aria-labelledby="refund-allow-title">
              <div className="store-refund-card-head">
                <span className="store-refund-chip store-refund-chip--ok">售后保障</span>
                <h3 id="refund-allow-title" className="store-refund-card-title">
                  一、支持全额退款 / 优先补发
                </h3>
              </div>
              <ul className="store-refund-list">
                <li>
                  <strong>缺货排单或预订未发：</strong>
                  付款成功后因库存售罄进入补货排单或预订状态，在尚未发货前您不愿继续等待的，可联系客服申请全额退款。
                </li>
                <li>
                  <strong>人工代充未开始办理：</strong>
                  人工代充订单在店主尚未开始办理前申请取消，或因客观原因无法办理的，支持原路或协商全额退款。
                </li>
                <li>
                  <strong>卡密无效或已被使用：</strong>
                  经核实确属本店发出的卡密本身无效或发货前已被使用的，优先免费为您补发；若无法补发，支持全额退款。
                </li>
                <li>
                  <strong>重复扣款或系统错付：</strong>
                  因网络波动导致的重复扣款或系统异常错付订单，经核实后全额原路退回。
                </li>
              </ul>
            </section>

            {/* ② 不支持退款的 5 条红线 */}
            <section className="store-refund-card store-refund-card--danger" aria-labelledby="refund-deny-title">
              <div className="store-refund-card-head">
                <span className="store-refund-chip store-refund-chip--danger">重要红线</span>
                <h3 id="refund-deny-title" className="store-refund-card-title">
                  二、不支持退款的 5 条红线
                </h3>
              </div>
              <ol className="store-refund-redlines">
                <li className="store-refund-redline-item">
                  <span className="store-refund-num" aria-hidden="true">1</span>
                  <div className="store-refund-redline-body">
                    <strong>自动发卡已显密或邮件送达且有效：</strong>
                    卡密已解锁查看或已送达收货邮箱且经核验正常有效，因主观反悔、拍错规格或买重申请退款的。
                  </div>
                </li>
                <li className="store-refund-redline-item">
                  <span className="store-refund-num" aria-hidden="true">2</span>
                  <div className="store-refund-redline-body">
                    <strong>人工代充已开始办理或已到账：</strong>
                    人工代充订单已开始充值办理或已成功充值到账的。
                  </div>
                </li>
                <li className="store-refund-redline-item">
                  <span className="store-refund-num" aria-hidden="true">3</span>
                  <div className="store-refund-redline-body">
                    <strong>买家使用或网络环境致账号异常：</strong>
                    兑换或充值成功后，因买家自身违规操作、高风险网络环境或共享账号导致的封号、限流或降智。
                  </div>
                </li>
                <li className="store-refund-redline-item">
                  <span className="store-refund-num" aria-hidden="true">4</span>
                  <div className="store-refund-redline-body">
                    <strong>账号不符条件或填错信息且已交付 / 耗额：</strong>
                    买家账号不符合商品页要求条件（如非 Free 状态、已有未到期订阅、处于风控状态）或填错账号信息，且已完成交付或已消耗额度的。
                  </div>
                </li>
                <li className="store-refund-redline-item">
                  <span className="store-refund-num" aria-hidden="true">5</span>
                  <div className="store-refund-redline-body">
                    <strong>超核验时效或拒不配合核验：</strong>
                    超过发货后 24 小时售后核验时效，或拒不提供兑换失败截图、账号状态等凭证配合核验的。
                  </div>
                </li>
              </ol>
            </section>

            {/* ③ 质保与特别约定 */}
            <section className="store-refund-card store-refund-card--gold" aria-labelledby="refund-warranty-title">
              <div className="store-refund-card-head">
                <span className="store-refund-chip store-refund-chip--gold">特别约定</span>
                <h3 id="refund-warranty-title" className="store-refund-card-title">
                  三、质保与特别约定
                </h3>
              </div>
              <p className="store-refund-gold-text">
                不同商品规格的质保范围与账号前提，均以具体商品页的「商品说明 / 购买须知」为准。如遇支付到账延迟、库存补货或兑换异常，请切勿重复下单，务必保留完整截图与订单号及时联系页面底部客服核实处理。
              </p>
            </section>
          </div>
        </article>
      ) : null}

      <div className="store-action-bar" style={{ marginTop: 22 }}>
        <Link to="/" className="store-btn store-btn--dark">
          返回首页选购
        </Link>
        <Link to="/orders" className="store-btn store-btn--ghost">
          前往我的订单
        </Link>
      </div>
    </section>
  );
}
