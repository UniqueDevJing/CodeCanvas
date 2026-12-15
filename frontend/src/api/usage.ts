import { apiGet } from './client';
import { demoFetchUsage, withDemoFallback } from './demo';
import type { UsageLedger } from '../types';

/**
 * GET /api/usage —— 成本台账。
 *
 * 返回里带 assumption 与 pricing：反事实的节省比例是算出来的，
 * 界面上必须把前提一起显示，否则这个数字脱离语境就没意义了。
 * 演示模式返回全零台账并标注未调用真实模型。
 */
export function fetchUsage(): Promise<UsageLedger> {
  return withDemoFallback(() => apiGet<UsageLedger>('/usage'), demoFetchUsage);
}
