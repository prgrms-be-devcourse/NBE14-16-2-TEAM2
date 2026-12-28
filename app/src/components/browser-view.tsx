import { WebView } from 'react-native-webview';

import type { usePageCommands } from '@/browser/use-page-commands';

type BrowserViewProps = {
  commands: ReturnType<typeof usePageCommands>;
};

// 서버의 명령으로 조작하는 페이지. OPEN을 받기 전에는 아무것도 없음
export function BrowserView({ commands }: BrowserViewProps) {
  const { page, webViewRef } = commands;
  if (!page) {
    return null;
  }
  return (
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
  );
}
