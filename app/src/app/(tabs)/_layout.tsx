import { Tabs } from 'expo-router';
import { SymbolView } from 'expo-symbols';

import { useDeviceRegistration } from '@/device/use-device-registration';

// 로그인한 뒤의 화면 묶음. (tabs)는 폴더 구분용이며 주소에는 포함되지 않음
export default function TabsLayout() {
  useDeviceRegistration();

  return (
    <Tabs>
      <Tabs.Screen
        name="chat"
        options={{
          title: '채팅',
          tabBarIcon: ({ color, size }) => (
            <SymbolView name={{ ios: 'message', android: 'chat', web: 'chat' }} tintColor={color} size={size} />
          ),
        }}
      />
      <Tabs.Screen
        name="sites"
        options={{
          title: '사이트',
          tabBarIcon: ({ color, size }) => (
            <SymbolView name={{ ios: 'globe', android: 'language', web: 'language' }} tintColor={color} size={size} />
          ),
        }}
      />
      <Tabs.Screen
        name="settings"
        options={{
          title: '설정',
          tabBarIcon: ({ color, size }) => (
            <SymbolView name={{ ios: 'gearshape', android: 'settings', web: 'settings' }} tintColor={color} size={size} />
          ),
        }}
      />
    </Tabs>
  );
}
