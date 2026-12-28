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
        <article className="store-prose">
          <h2>退款说明</h2>
          <p>数字虚拟商品具有即时交付与不可回收的特殊属性，具体售后与退款规则如下：</p>
          <h3>1. 支持全额退款的情形</h3>
          <ul>
            <li>付款成功后因库存售罄进入补货排单，您不愿继续等待且尚未发货的，可联系客服全额退款。</li>
            <li>人工代充订单在店主尚未完成充值前，因客观原因无法办理的，支持原路或协商全额退款。</li>
            <li>因重复扣款或系统异常导致的错付订单，经核实后全额退回。</li>
          </ul>
          <h3>2. 需人工售后核实的情形</h3>
          <ul>
            <li>自动发卡订单在明文卡密已解锁查看或已邮件送达后，不支持无理由自动退款。</li>
            <li>如遇卡密无法兑换或兑换异常，请保留截图并携带订单号联系客服，经核实确认后为您补发或退款。</li>
          </ul>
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
