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

export function draft(text: string) {
  try {
    const data = JSON.parse(text)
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
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

export function client(token: string) {
  return async function request<T>(path: string, body?: object, key?: string): Promise<T> {
    const headers: Record<string, string> = { Authorization: 'Bearer ' + token }
    if (key) headers['Idempotency-Key'] = key
    if (body && !(body instanceof FormData)) headers['Content-Type'] = 'application/json'
    const response = await fetch('/api/v1/' + path, {
      method: body ? 'POST' : 'GET',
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
      )
    if (!data) throw Error('Пустой ответ сервера.')
    return data
  }
}
export type Api = ReturnType<typeof client>
