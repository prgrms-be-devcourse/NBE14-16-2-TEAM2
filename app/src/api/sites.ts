import { apiRequest } from '@/api/client';

export type AllowedSite = {
  siteId: number; // 허용을 해제할 때 사용
  siteOrigin: string; // 명령의 siteOrigin과 같은 형식
  allowedAt: string;
};

// 사용자가 허용한 사이트. 해제한 사이트는 없고, 최근에 허용한 순서
export async function getAllowedSites(): Promise<AllowedSite[]> {
  const { sites } = await apiRequest<{ sites: AllowedSite[] }>('/api/sites');
  return sites;
}
