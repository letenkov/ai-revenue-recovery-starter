export const roles = {
  ADMIN: 'Администратор',
  ANALYST: 'Аналитик',
  CONTROLLER: 'Контролёр',
  AUDITOR: 'Аудитор',
}
export type Role = keyof typeof roles
export type Dashboard = { potential: string; confirmed: string; recovered: string; blockedCount: number }
export type Finding = {
  id: string
  revisionId: string
  rowVersion: number
  status: string
  contractId: string
  potential: string
  evidenceIds: string[]
  period: string
}
export type Breakdown = { revisionId: string; expected: string; invoiced: string; sources: string[] }
export type CaseDetail = Finding & { breakdown: Breakdown }
export type Fragment = { id: string; sourceId: string; sourceHash: string; excerpt: string; locator: string }
export type List = { items: Finding[]; truncated: boolean }
export type Job = { id: string; status: string; correlationId: string }
export const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/

export function money(value: string) {
  const [whole, fraction] = value.split('.')
  return whole.replace(/\B(?=(\d{3})+(?!\d))/g, '\u00a0') + ',' + fraction + ' ₽'
}

export function amount(value: string) {
  const normalized = value.trim().replace(',', '.')
  if (!/^\d{1,17}\.\d{2}$/.test(normalized) || !/[1-9]/.test(normalized))
    throw Error('Введите положительную сумму с двумя знаками после запятой.')
  return normalized
}

const reviewHints: Record<string, string> = {
  VERSION_COVERAGE: 'Версия не покрывает месяц или есть пересечение версий.',
  REGISTER_MISMATCH: 'Условия документа расходятся с реестром.',
  SOURCE_MISMATCH: 'Не удалось проверить источник.',
  INVALID_DATES: 'Проверьте даты действия тарифа.',
  INVALID_VALUE: 'Проверьте числовые значения.',
  UNSUPPORTED_OR_AMBIGUOUS: 'Текст неоднозначен или формат не поддерживается.',
}

export function extraction(text: string) {
  try {
    const data = JSON.parse(text)
    if (data.model !== 'fixture-v1' || !data.proposal) return
    const p = data.proposal
    if (p.needs_review === true) {
      const code = p.ambiguities?.[0]
      return { warning: Object.hasOwn(reviewHints, code) ? reviewHints[code] : 'Нужна ручная проверка.' }
    }
    if (
      p.needs_review === false &&
      p.currency === 'RUB' &&
      [p.base_fee, p.overage_price].every((v) => typeof v === 'string' && /^\d+\.\d{2}$/.test(v)) &&
      Number.isSafeInteger(p.included_qty) &&
      p.included_qty >= 0 &&
      [
        p.effective_from,
        p.effective_to_exclusive,
        data.snapshotId,
        data.versionId,
        data.contractId,
        data.documentHash,
      ].every((v) => typeof v === 'string' && v.length > 0) &&
      Array.isArray(p.evidence) &&
      p.evidence.length === 6 &&
      p.ambiguities?.length === 0
    ) {
      const dates = p.evidence.find((e: { field: string }) => e.field === 'effective_from')
      if (typeof dates?.quote !== 'string') return
      return {
        label: [data.snapshotId, data.contractId, data.versionId].join(' · '),
        hash: data.documentHash as string,
        dates: dates.quote as string,
        terms:
          money(p.base_fee) + ' за ' + p.included_qty + ' заявок, сверх лимита ' + money(p.overage_price),
        draft: data.draft as unknown,
      }
    }
  } catch {
    // The operator may still be entering JSON.
  }
}

export function draft(text: string) {
  try {
    const parsed = JSON.parse(text)
    const data = 'proposal' in parsed || 'model' in parsed ? extraction(text)?.draft : parsed
    if (
      typeof data.termId === 'string' &&
      uuid.test(data.termId) &&
      Number.isSafeInteger(data.expectedVersion) &&
      data.expectedVersion >= 0 &&
      typeof data.source?.quote === 'string' &&
      typeof data.source.file === 'string'
    )
      return {
        id: data.termId as string,
        version: data.expectedVersion as number,
        quote: data.source.quote as string,
        file: data.source.file as string,
      }
  } catch {
    /* Incomplete paste. */
  }
}

const errors: Record<number, string> = {
  401: 'Проверьте токен и войдите снова.',
  403: 'У этой роли нет доступа.',
  404: 'Объект не найден. Проверьте идентификатор.',
  409: 'Конфликт данных. Обновите страницу раздела и проверьте версию и суммы.',
  422: 'Проверьте введённые данные.',
  503: 'Сервис временно недоступен. Повторите позже.',
}

export class ApiError extends Error {
  status: number
  detail?: string
  constructor(status: number, message: string, detail?: string) {
    super(message)
    this.status = status
    this.detail = detail
  }
}

export function client(token: string) {
  return async function request<T>(path: string, body?: object, key?: string): Promise<T> {
    const headers: Record<string, string> = { Authorization: 'Bearer ' + token }
    if (key) headers['Idempotency-Key'] = key
    if (body && !(body instanceof FormData)) headers['Content-Type'] = 'application/json'
    const response = await fetch('/api/v1/' + path, {
      method: body || key ? 'POST' : 'GET',
      headers,
      redirect: 'error',
      cache: 'no-store',
      signal: AbortSignal.timeout(30000),
      body: body instanceof FormData ? body : JSON.stringify(body),
    }).catch(() => {
      throw Error('Нет ответа сервера. Проверьте состояние операции перед повтором.')
    })
    const data = await response.json().catch(() => null)
    if (!response.ok)
      throw new ApiError(
        response.status,
        [errors[response.status] || 'Ошибка HTTP ' + response.status, data?.message, data?.correlationId]
          .filter(Boolean)
          .join(' · '),
        data?.message,
      )
    if (!data) throw Error('Пустой ответ сервера.')
    return data
  }
}
export type Api = ReturnType<typeof client>
