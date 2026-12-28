import { Stack } from 'expo-router';
import { StyleSheet } from 'react-native';
import { WebView } from 'react-native-webview';

import { useCommandLoop } from '@/browser/use-command-loop';
import { usePageCommands } from '@/browser/use-page-commands';
import { ThemedText } from '@/components/themed-text';
import { ThemedView } from '@/components/themed-view';
import { Spacing } from '@/constants/theme';

// 앱 안의 브라우저 화면. 이 화면이 열려 있는 동안 서버의 명령대로 페이지를 열고 조작함
export default function BrowserScreen() {
  const {
    page,
    webViewRef,
    handleMessage,
    handleNavigationRequest,
    handleLoadStart,
    handleLoadEnd,
    handleLoadError,
    executeCommand,
  } = usePageCommands();
  const status = useCommandLoop(executeCommand);

  return (
    <ThemedView style={styles.container}>
      <Stack.Screen options={{ headerShown: true, title: '브라우저' }} />

      <ThemedText accessibilityLiveRegion="polite" type="small" style={styles.status}>
        {status}
      </ThemedText>

      {page && (
        <WebView
          key={page.id}
          ref={webViewRef}
          source={{ uri: page.url }}
          onMessage={handleMessage}
          onShouldStartLoadWithRequest={handleNavigationRequest}
          onLoadStart={handleLoadStart}
          onLoadEnd={handleLoadEnd}
          onError={handleLoadError}
          setSupportMultipleWindows={false}
        />
      )}
    </ThemedView>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
  status: {
    padding: Spacing.three,
  },
});
