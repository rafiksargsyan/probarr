import { Box, Chip, Tooltip } from '@mui/material';
import type { AudioTrack, LegacyExclusion, MediaInfo, MovieReleaseCandidate, Release, SubtitleTrack } from '../../types';

export type ReleaseStatus = 'legacy' | 'replaced' | 'nonLegacy';

// Missing/null flags come from data stored before the flags existed - all of it was legacy.
export function releaseStatus(r: Release): ReleaseStatus {
  if (r.legacy === false) return 'nonLegacy';
  return r.replacedBy ? 'replaced' : 'legacy';
}

const STATUS_ORDER: Record<ReleaseStatus, number> = { legacy: 0, nonLegacy: 1, replaced: 2 };

/** Legacy view first, then releases outside the legacy algorithm, then replaced ones. */
export function sortReleases(releases: Release[]): Release[] {
  return [...releases].sort((a, b) => STATUS_ORDER[releaseStatus(a)] - STATUS_ORDER[releaseStatus(b)]);
}

export function ReleaseStatusChip({ release }: { release: Release }) {
  const status = releaseStatus(release);
  if (status === 'legacy') {
    return (
      <Tooltip title="Legacy algorithm: current release (returned by the regular client APIs)">
        <Chip label="Legacy" size="small" color="success" />
      </Tooltip>
    );
  }
  if (status === 'replaced') {
    return (
      <Tooltip title={`Replaced by ${release.replacedBy} in the legacy algorithm; kept for the full release list`}>
        <Chip label={`Replaced → ${release.replacedBy!.slice(0, 8)}…`} size="small" variant="outlined" />
      </Tooltip>
    );
  }
  return (
    <Tooltip title="Outside the legacy algorithm (only in the full release list)">
      <Chip label="Non-legacy" size="small" color="info" />
    </Tooltip>
  );
}

/** e.g. "#2 ru · DUB · PIFAGOR · ac3 — Dub, Pifagor" */
function trackLabel(t: AudioTrack | SubtitleTrack): string {
  const type = 'voiceType' in t ? t.voiceType : (t as SubtitleTrack).subsType;
  const details = [t.language ?? '?', type, t.author, t.codec].filter(Boolean).join(' · ');
  return `#${t.streamIndex} ${details}${t.title ? ` — ${t.title}` : ''}${t.legacy === false ? ' (non-legacy)' : ''}`;
}

/** "legacy/total" track count, listing the tracks on hover; the legacy algorithm only uses (and the regular APIs only show) legacy tracks. */
export function TrackCount({ tracks }: { tracks: (AudioTrack | SubtitleTrack)[] | null | undefined }) {
  const all = tracks ?? [];
  const legacy = all.filter((t) => t.legacy !== false).length;
  return (
    <Tooltip
      title={
        <>
          <div>{`${legacy} used by the legacy algorithm, ${all.length} in total`}</div>
          {all.map((t) => <div key={t.streamIndex}>{trackLabel(t)}</div>)}
        </>
      }
    >
      <span>{legacy === all.length ? all.length : `${legacy}/${all.length}`}</span>
    </Tooltip>
  );
}

/** e.g. "hevc 10-bit DV 8.1" */
export function videoSummary(info: MediaInfo | null | undefined): string {
  if (!info?.videoCodec) return '—';
  const parts = [info.videoCodec];
  if (info.bitDepth && info.bitDepth !== 8) parts.push(`${info.bitDepth}-bit`);
  if (info.hdr === 'DOLBY_VISION') {
    parts.push(info.dvProfile != null ? `DV ${info.dvProfile}${info.dvCompatibilityId != null ? `.${info.dvCompatibilityId}` : ''}` : 'DV');
  } else if (info.hdr && info.hdr !== 'SDR') {
    parts.push(info.hdr);
  }
  if (info.interlaced) parts.push('interlaced');
  return parts.join(' ');
}

const EXCLUSION_LABELS: Record<LegacyExclusion, string> = {
  AV1: 'AV1',
  DOLBY_VISION: 'DV',
  LQ_GROUP: 'LQ group',
  LOW_BITRATE_BLURAY: 'Low-bitrate BR',
};

/** Why a candidate is kept but ignored by the legacy algorithm; "—" when it's a regular candidate. */
export function CandidateMarks({ candidate }: { candidate: MovieReleaseCandidate }) {
  const marks = candidate.legacyExclusions ?? [];
  if (!marks.length) return <>—</>;
  return (
    <Tooltip title="Kept as a candidate but ignored by the legacy algorithm">
      <Box sx={{ display: 'flex', gap: 0.5, flexWrap: 'wrap' }}>
        {marks.map((m) => (
          <Chip key={m} label={EXCLUSION_LABELS[m] ?? m} size="small" color="info" variant="outlined" />
        ))}
      </Box>
    </Tooltip>
  );
}
