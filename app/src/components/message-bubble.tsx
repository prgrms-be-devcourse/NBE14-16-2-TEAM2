import { StyleSheet } from 'react-native';

import type { Message } from '@/chat/messages';
import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

type MessageBubbleProps = Pick<Message, 'role' | 'content'>;

// 글만 보여 주는 말풍선. 사용자는 오른쪽, 에이전트는 왼쪽
export function MessageBubble({ role, content }: MessageBubbleProps) {
  const isUser = role === 'USER';

  return (
    <ThemedView
      type={isUser ? 'backgroundSelected' : 'backgroundElement'}
      style={[styles.bubble, isUser ? styles.right : styles.left]}>
      <ThemedText>{content}</ThemedText>
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  bubble: {
    maxWidth: '80%',
    paddingHorizontal: Spacing.three,
    paddingVertical: Spacing.two,
    borderRadius: Spacing.three,
  },
  left: {
    alignSelf: 'flex-start',
  },
  right: {
    alignSelf: 'flex-end',
  },
});
