import { useState } from 'react';
import { getSafeHttpUrl, isDirectVideoUrl } from '../lib/format';

interface DemoVideoCardProps {
  demoVideoUrl?: string;
  heading?: string;
  title?: string;
  subtitle?: string;
  linkLabel?: string;
}

export function DemoVideoCard({
  demoVideoUrl,
  heading = '代充 / 使用演示视频',
  title = '实操演示视频',
  subtitle = '新客可先看演示了解流程，老客可直接跳过继续操作',
  linkLabel = '前往观看演示视频',
}: DemoVideoCardProps) {
  const [expanded, setExpanded] = useState<boolean>(false);
  const safeUrl = getSafeHttpUrl(demoVideoUrl);

  if (!safeUrl) {
    return null;
  }

  const directPlayable = isDirectVideoUrl(safeUrl);

  return (
    <div className="store-v5-video-section">
      <div className="store-v5-video-top">
        <span className="store-v5-video-heading">{heading}</span>
        <a
          href={safeUrl}
          target="_blank"
          rel="noopener noreferrer"
          className="store-v5-video-top-link"
        >
          {linkLabel} ↗
        </a>
      </div>

      <div className="store-v5-video-bar">
        <div className="store-v5-video-bar-left">
          <span className="store-v5-video-play-icon" aria-hidden="true">
            ▶
          </span>
          <div className="store-v5-video-copy">
            <div className="store-v5-video-title">{title}</div>
            <div className="store-v5-video-sub">{subtitle}</div>
          </div>
        </div>

        <div className="store-v5-video-actions">
          {directPlayable ? (
            <button
              type="button"
              className="store-v5-video-toggle"
              onClick={() => setExpanded((prev) => !prev)}
            >
              {expanded ? '收起播放' : '展开播放'}
            </button>
          ) : null}
          <a
            href={safeUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="store-v5-video-ext-btn"
          >
            <span className="store-label-desktop">{linkLabel} ↗</span>
            <span className="store-label-mobile">观看视频</span>
          </a>
        </div>
      </div>

      {directPlayable && expanded ? (
        <div className="store-v5-video-player-wrap">
          <video
            src={safeUrl}
            controls
            playsInline
            preload="metadata"
            className="store-v5-video-player"
          />
        </div>
      ) : null}
    </div>
  );
}
