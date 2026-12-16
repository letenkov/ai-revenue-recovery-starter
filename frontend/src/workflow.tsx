import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ArrowRight, FileUp, FileCheck2, Search, Play, CheckCircle } from 'lucide-react'
import {
  amount,
  draft,
  money,
  uuid,
  type Api,
  type Finding,
  type Fragment,
  type Job,
  type Role,
} from './api.ts'

export function useTask() {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function run(action: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setError('')
    try {
      await action()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Ошибка запроса')
    } finally {
      setBusy(false)
    }
  }
  return { busy, run, alert: error && <p role="alert">{error}</p> }
}

function Action({ submit, children }: { submit: (data: FormData) => Promise<void>; children: ReactNode }) {
  const task = useTask()
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault()
        const data = new FormData(e.currentTarget)
        void task.run(() => submit(data))
      }}
    >
      <fieldset disabled={task.busy}>{children}</fieldset>
      {task.busy && <p role="status">Обработка…</p>}
      {task.alert}
    </form>
  )
}

function field(data: FormData, key: string) {
  const text = String(data.get(key) ?? '').trim()
  if (!text) throw Error('Заполните все обязательные поля.')
  return text
}

function reason() {
  return (
    <label>
      Основание
      <textarea
        name="reason"
        required
        rows={3}
        placeholder="Что вы проверили и почему приняли такое решение?"
      />
    </label>
  )
}

export function Terms({ api }: { api: Api }) {
  const [text, setText] = useState('')
  const [approved, setApproved] = useState('')
  const item = draft(text)
  return (
    <section className="panel narrow">
      <FileCheck2 />
      <h2>Проверка тарифа</h2>
      <p>
        Сверьте даты и ставку с договором через inspect. Вставьте полный JSON из команды draft. Цитата ниже
        взята из вставленного текста.
      </p>
      {approved && <p className="success">Тариф утверждён · {approved}</p>}
      <Action
        submit={async (data) => {
          if (!item) return
          await api('contract-terms/' + item.id + '/approval', {
            expectedVersion: item.version,
            reason: field(data, 'reason'),
          })
          setApproved(item.id)
          setText('')
        }}
      >
        <label>
          Черновик JSON
          <textarea
            required
            rows={4}
            value={text}
            onChange={(e) => {
              setText(e.target.value)
              setApproved('')
            }}
          />
        </label>
        {text && !item && <p role="alert">Проверьте JSON черновика.</p>}
        {item && (
          <div key={item.id} className="stack">
            <small>
              {item.file} · {item.id} · версия {item.version}
            </small>
            <blockquote>{item.quote}</blockquote>
            {reason()}
            <button>Утвердить тариф</button>
          </div>
        )}
      </Action>
    </section>
  )
}

export function Jobs({ role, api, period }: { role: Role; api: Api; period: string }) {
  const [job, setJob] = useState<Job>()
  const key = useRef(crypto.randomUUID())
  const active = useRef(true)
  useEffect(
    () => () => {
      active.current = false
    },
    [],
  )
  async function watch(current: Job) {
    for (let i = 0; active.current; i++) {
      setJob(current)
      if (['SUCCEEDED', 'FAILED'].includes(current.status)) return
      if (i === 45) throw Error('Задание ещё выполняется. Проверьте статус по ID позже.')
      await new Promise((resolve) => setTimeout(resolve, 1000))
      if (active.current) current = await api<Job>('jobs/' + current.id)
    }
  }
  const upload = role === 'ADMIN'
  return (
    <div className="narrow stack">
      {role !== 'AUDITOR' && (
        <section className="panel">
          {upload ? <FileUp /> : <Play />}
          <h2>{upload ? 'Импорт снимка' : 'Сверка за ' + period}</h2>
          <Action
            submit={async (data) => {
              const file = data.get('snapshot')
              if (upload && (!(file instanceof File) || !file.size || file.size > 25000000))
                throw Error('Выберите непустой ZIP до 25 МБ.')
              setJob(undefined)
              const result = await api<Job>(
                upload ? 'imports' : 'runs',
                upload ? data : { period, snapshotId: field(data, 'snapshotId') },
                key.current,
              )
              key.current = crypto.randomUUID()
              await watch(result)
            }}
          >
            {upload ? (
              <label>
                Архив с manifest.json и файлами снимка
                <input
                  type="file"
                  name="snapshot"
                  required
                  accept=".zip"
                  onChange={() => (key.current = crypto.randomUUID())}
                />
              </label>
            ) : (
              <label>
                ID снимка
                <input
                  name="snapshotId"
                  defaultValue="DEMO-2026-11"
                  required
                  onChange={() => (key.current = crypto.randomUUID())}
                />
              </label>
            )}
            <button>
              {upload ? 'Загрузить ZIP' : 'Запустить сверку'}
              <ArrowRight />
            </button>
          </Action>
        </section>
      )}
      {job && (
        <section className="panel" role="status">
          <strong>{job.status}</strong>
          {job.status === 'FAILED' && (
            <p>
              Причина доступна в журнале JOB_FAILED по ID корреляции. Проверьте данные перед новым запуском.
            </p>
          )}
          {job.status === 'SUCCEEDED' && (
            <p>
              {upload
                ? 'Снимок загружен. Контролёр может подготовить черновик.'
                : 'Задание выполнено. Проверьте результаты в сводке.'}
            </p>
          )}
          <small>
            ID задания · {job.id}
            <br />
            ID корреляции · {job.correlationId}
          </small>
        </section>
      )}
      <section className="panel">
        <h2>Статус задания</h2>
        <Action
          submit={async (data) => {
            const id = field(data, 'id')
            if (!uuid.test(id)) throw Error('Введите UUID задания.')
            setJob(await api<Job>('jobs/' + id))
          }}
        >
          <label>
            ID задания
            <input name="id" required placeholder="UUID" />
          </label>
          <button className="secondary">
            <Search />
            Проверить
          </button>
        </Action>
      </section>
    </div>
  )
}

export const statuses: Record<string, string> = {
  CANDIDATE: 'На проверке',
  CONFIRMED: 'Подтверждено',
  REJECTED: 'Отклонено',
  PARTIALLY_RECOVERED: 'Частично возвращено',
  RECOVERED: 'Возвращено',
}
export function Badge({ status }: { status: string }) {
  return <span className={'badge ' + status}>{statuses[status] ?? status}</span>
}

function Evidence({ api, id, index }: { api: Api; id: string; index: number }) {
  const [fragment, set] = useState<Fragment>()
  const task = useTask()
  return (
    <details
      onToggle={(e) => {
        if (e.currentTarget.open && !fragment)
          void task.run(async () => set(await api<Fragment>('evidence/' + encodeURIComponent(id))))
      }}
    >
      <summary>
        Источник {index + 1} {fragment && ' · ' + fragment.sourceId}
      </summary>
      {task.busy && 'Загрузка…'}
      {task.alert}
      {fragment && (
        <>
          <blockquote>{fragment.excerpt}</blockquote>
          <small>
            {fragment.locator}
            <br />
            SHA-256 · {fragment.sourceHash}
          </small>
        </>
      )}
    </details>
  )
}

export function Detail({ item, role, api, done }: { item: Finding; role: Role; api: Api; done: () => void }) {
  const [decision, choose] = useState('CONFIRM')
  const review = item.status === 'CANDIDATE'
  const receipt = ['CONFIRMED', 'PARTIALLY_RECOVERED'].includes(item.status)
  const key = useRef(crypto.randomUUID())
  return (
    <div className="detail">
      <section className="panel">
        <Badge status={item.status} />
        <h2>Договор {item.contractId}</h2>
        <small>Исходное расхождение · {item.period}</small>
        <h2>{money(item.potential)}</h2>
        <p>Начислено по тарифу больше, чем выставлено по активным счетам. Суммы без НДС.</p>
        <small>
          Дело · {item.id}
          <br />
          Ревизия · {item.revisionId}
          <br />
          Версия · {item.rowVersion}
        </small>
        <h3>Доказательства ({item.evidenceIds.length})</h3>
        {item.evidenceIds.map((id, index) => (
          <Evidence key={id} {...{ api, id, index }} />
        ))}
      </section>
      {role === 'CONTROLLER' && (review || receipt) && (
        <section className="panel">
          <h2>{review ? 'Решение по находке' : 'Учёт поступления'}</h2>
          <Action
            submit={async (data) => {
              const common = { expectedVersion: item.rowVersion, reason: field(data, 'reason') }
              const value = field(data, 'amount')
              const path = 'findings/' + item.id
              if (review) {
                const confirmedAmount = decision === 'REJECT' ? '0.00' : amount(value)
                await api(path + '/review', { ...common, decision, confirmedAmount })
              } else {
                await api(
                  path + '/recoveries',
                  {
                    ...common,
                    paymentId: field(data, 'paymentId'),
                    allocationId: field(data, 'allocationId'),
                    amount: amount(value),
                  },
                  key.current,
                )
              }
              done()
            }}
          >
            {review ? (
              <label>
                Решение
                <select value={decision} onChange={(e) => choose(e.target.value)}>
                  <option value="CONFIRM">Подтвердить</option>
                  <option value="REJECT">Отклонить</option>
                </select>
              </label>
            ) : (
              <>
                <p>Сверьте платёж из нового снимка с делом и остатком подтверждённой суммы.</p>
                <label>
                  ID платежа
                  <input name="paymentId" required />
                </label>
                <label>
                  ID распределения
                  <input name="allocationId" required />
                </label>
              </>
            )}
            <label>
              Сумма, ₽
              <input
                key={decision}
                name="amount"
                required
                inputMode="decimal"
                placeholder="0,00"
                defaultValue={decision === 'REJECT' ? '0.00' : ''}
                readOnly={decision === 'REJECT'}
              />
            </label>
            {reason()}
            <button>
              <CheckCircle />
              {review ? 'Сохранить решение' : 'Учесть поступление'}
            </button>
          </Action>
        </section>
      )}
    </div>
  )
}
