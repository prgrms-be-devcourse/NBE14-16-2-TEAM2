import { StyleSheet, View } from 'react-native';
import { WebView } from 'react-native-webview';

import type { usePageCommands } from '@/browser/use-page-commands';

type BrowserViewProps = {
  commands: ReturnType<typeof usePageCommands>;
  isUserControl: boolean; // 직접 하기 카드를 받아 사용자가 조작하는 중인지
};

// 서버의 명령으로 조작하는 페이지. OPEN을 받기 전에는 아무것도 없음
// 직접 할 때가 아니면 사용자는 볼 수만 있음. 제출한 뒤 사용자가 이전 신청의 완료 화면을 열면 이번 신청의 결과로 읽힘
// 화면을 읽어 주는 기능(TalkBack)으로도 누를 수 있으므로 함께 막음. 앱이 스크립트로 누르는 것은 막히지 않음
export function BrowserView({ commands, isUserControl }: BrowserViewProps) {
  const { webViewRef } = commands;
  const page = commands.pages.current;
  if (!page) {
    return null;
  }
  return (
    <View
      pointerEvents={isUserControl ? 'auto' : 'none'}
      accessibilityElementsHidden={!isUserControl}
      importantForAccessibility={isUserControl ? 'auto' : 'no-hide-descendants'}
      style={styles.container}>
      <WebView
        key={page.id}
        ref={webViewRef}
        source={{ uri: page.url }}
        onMessage={commands.handleMessage}
        onShouldStartLoadWithRequest={commands.handleNavigationRequest}
        onLoadStart={commands.handleLoadStart}
        onLoadEnd={commands.handleLoadEnd}
        onError={commands.handleLoadError}
        setSupportMultipleWindows={false}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
  },
});
