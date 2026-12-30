import { Pressable, StyleSheet, TextInput } from 'react-native';
import { useState } from 'react';

import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

type ChatInputProps = {
  onSend: (content: string) => Promise<boolean>; // 보내지 못하면 false
};

// 채팅 화면 아래의 입력칸과 보내기 버튼
export function ChatInput({ onSend }: ChatInputProps) {
  const theme = useTheme();

  const [text, setText] = useState('')
  const [isSending, setIsSending] = useState(false);

  async function handleSend() {
    const content = text.trim(); // 앞뒤 공백 제거
    if (!content || isSending) {
      return; // 빈 글은 보내지 않음. 빠르게 두 번 눌러도 한 번만 보냄
    }
    setIsSending(true);
    const isSent = await onSend(content);
    setIsSending(false);
    if (isSent) {
      setText(''); // 보내지 못한 글은 다시 보낼 수 있게 남겨 둠
    }
  }

  return (
    <ThemedView style={styles.container}>
      <TextInput
        accessibilityLabel="메시지"
        multiline
        editable={!isSending}
        maxLength={1000}
        placeholder="메시지를 입력하세요"
        value = { text}
        onChangeText={setText}

        placeholderTextColor={theme.textSecondary}
        style={[styles.input, { color: theme.text, backgroundColor: theme.backgroundElement }]}
      />
      <Pressable
        accessibilityRole="button"
        disabled={isSending}
        onPress={handleSend}
        style={[styles.button, { backgroundColor: theme.backgroundSelected }]}>
        <ThemedText>{isSending ? '보내는 중' : '보내기'}</ThemedText>
      </Pressable>
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  container: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: Spacing.two,
    padding: Spacing.two,
  },
  // 글이 길어도 대화가 보이도록 높이를 제한
  input: {
    flex: 1,
    maxHeight: 120,
    paddingHorizontal: Spacing.three,
    paddingVertical: Spacing.two,
    borderRadius: Spacing.three,
    fontSize: 16,
  },
  button: {
    paddingHorizontal: Spacing.three,
    paddingVertical: Spacing.two,
    borderRadius: Spacing.three,
  },
});
