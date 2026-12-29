import { Pressable, StyleSheet, TextInput } from 'react-native';
import { useState } from 'react';

import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';
import { useTheme } from '@/hooks/use-theme';

type ChatInputProps = {
  placeholder: string;
  sendLabel: string; // 글을 쓰는 중에는 placeholder가 안 보이므로, 새 요청인지 답인지 버튼으로 구분
  reflectedText: string | null; // 응답은 받지 못했지만 대화에 반영된 글
  onSend: (content: string) => Promise<boolean>; // 보내지 못하면 false
};

// 채팅 화면 아래의 입력칸과 보내기 버튼
export function ChatInput({ placeholder, sendLabel, reflectedText, onSend }: ChatInputProps) {
  const theme = useTheme();

  const [text, setText] = useState('')
  const [isSending, setIsSending] = useState(false);

  // 이미 반영된 글을 남겨 두면 다시 눌렀을 때 새 요청이 되므로 지움. 그사이 고친 글은 그대로 둠
  const [checkedText, setCheckedText] = useState(reflectedText);
  if (reflectedText !== checkedText) {
    setCheckedText(reflectedText);
    if (text.trim() === reflectedText) {
      setText('');
    }
  }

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
        placeholder={placeholder}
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
        <ThemedText>{isSending ? '보내는 중' : sendLabel}</ThemedText>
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
