import { FlatList, StyleSheet } from 'react-native';

import { SAMPLE_MESSAGES } from '@/chat/sample-messages';
import { MessageItem } from '@/components/message-item';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

// 채팅 화면. 오래된 메시지부터 차례로 표시
export default function ChatScreen() {
  return (
    <ThemedView style={styles.container}>
      <FlatList
        data={SAMPLE_MESSAGES}
        keyExtractor={(message) => String(message.id)}
        renderItem={({ item }) => <MessageItem message={item} />}
        contentContainerStyle={styles.messages}
      />
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  messages: {
    gap: Spacing.three,
    padding: Spacing.three,
  },
});
