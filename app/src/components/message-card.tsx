import type { ReactNode } from 'react';
import { StyleSheet } from 'react-native';

import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

type MessageCardProps = {
  content: string;
  title: string;
  children: ReactNode;
};

// 카드의 공통 틀. 안내 글과 제목을 보여 주고, 나머지는 카드마다 채움
export function MessageCard({ content, title, children }: MessageCardProps) {
  return (
    <ThemedView type="backgroundElement" style={styles.card}>
      <ThemedText type="small" themeColor="textSecondary">
        {content}
      </ThemedText>
      <ThemedText style={styles.title}>{title}</ThemedText>
      {children}
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  card: {
    gap: Spacing.two,
    padding: Spacing.three,
    borderRadius: Spacing.three,
  },
  title: {
    fontSize: 18,
    fontWeight: 700,
  },
});
