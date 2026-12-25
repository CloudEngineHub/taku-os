/** `TakuFeedCard` root: renders one FeedCard body (`taku.feed-card/1`) using NSH GenUI (`taku-nsh-1`) or readable fallback for historical records. */
import React, {useCallback, useEffect, useMemo, useState} from 'react';
import {StyleSheet, View} from 'react-native';
import {FeedText} from './feedVisual';
import {CardSurfaceContext, CardThemeContext} from './cardTheme';
import {getCard, onCardChanged, reportCardHeight} from './native';
import {extractNshProjectRef, type NshProjectRef} from '../model/nshGenUi';
import {NshGenUiSurface} from '../components/NshGenUiSurface';

export type FeedCard = {
  schema: 'taku.feed-card/1';
  id: string;
  summary: string;
  source: {id: string; app: string; package?: string; icon?: string};
  layout?: {span?: 'full' | 'half'; surface?: 'card' | 'control' | 'media'};
  ui: {
    catalog: string;
    project?: Partial<NshProjectRef>;
    state?: Record<string, unknown>;
  };
  actions?: Record<string, {label?: string; intent: {type: string}}>;
  [key: string]: unknown;
};

export function parseFeedCard(json: string | null): FeedCard | null {
  if (!json) return null;
  try {
    const card = JSON.parse(json);
    if (card?.schema !== 'taku.feed-card/1' || !card.ui) return null;
    if (card.ui.catalog === 'taku-nsh-1' && card.ui.project) return card as FeedCard;
    // Historical legacy cards are still parseable strictly to render their stored readable summary.
    if (typeof card.summary === 'string' && card.summary.trim().length > 0) return card as FeedCard;
    return null;
  } catch {
    return null;
  }
}

function SummaryFallback({text}: {text: string}) {
  return (
    <View style={styles.fallback} testID="feed-legacy-summary">
      <FeedText text={text || 'Card content is unavailable.'} tone="secondary"/>
    </View>
  );
}

/** Pure card body: renders NSH project via SurfaceControlViewHost, or readable fallback for legacy cards. */
export function FeedCardView({card, onHeight}: {card: FeedCard; onHeight?: (height: number) => void}) {
  const project = useMemo(() => {
    if (card.ui.catalog !== 'taku-nsh-1') return null;
    const raw = card.ui.project ?? {};
    return extractNshProjectRef({
      schema: 'taku.nsh-genui/1',
      presentationRef: raw.presentationRef ?? `feed:${card.id}`,
      projectId: raw.projectId,
      projectRevision: raw.projectRevision ?? 1,
      artifactKey: raw.artifactKey,
      buildId: raw.buildId,
      params: raw.params ?? card.ui.state,
      fallbackText: card.summary,
    });
  }, [card]);

  const half = card.layout?.span === 'half';
  return (
    <View
      collapsable={false}
      style={[styles.root, half && styles.half]}
      onLayout={(e) => onHeight?.(e.nativeEvent.layout.height)}
    >
      <CardThemeContext.Provider value="light">
        <CardSurfaceContext.Provider value="feed">
          {project ? (
            <NshGenUiSurface
              project={project}
              surface="feed"
              height={half ? 180 : 280}
              fallbackText={card.summary}
            />
          ) : (
            <SummaryFallback text={card.summary}/>
          )}
        </CardSurfaceContext.Provider>
      </CardThemeContext.Provider>
    </View>
  );
}

/** Registered with AppRegistry as `TakuFeedCard`; initial props `{cardId}`. */
export default function FeedCardRoot({cardId}: {cardId: string}) {
  const [version, setVersion] = useState(0);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const card = useMemo(() => parseFeedCard(getCard(cardId)), [cardId, version]);
  useEffect(() => {
    const subscription = onCardChanged(cardId, () => setVersion((v) => v + 1));
    return () => subscription.remove();
  }, [cardId]);
  const onHeight = useCallback((height: number) => reportCardHeight(cardId, Math.ceil(height)), [cardId]);
  if (!card) return <View style={styles.root} onLayout={e => onHeight(e.nativeEvent.layout.height)}/>;
  return <FeedCardView card={card} onHeight={onHeight}/>;
}

const styles = StyleSheet.create({
  root: {backgroundColor: 'transparent', alignSelf: 'stretch'},
  half: {aspectRatio: 1},
  fallback: {padding: 12},
});
