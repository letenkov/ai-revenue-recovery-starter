import { useEffect, useRef, useState, type ReactNode } from 'react'
import { ArrowRight, FileUp, FileCheck2, Search, Play, CheckCircle } from 'lucide-react'
import {
  ApiError,
  amount,
  draft,
  extraction,
  money,
  uuid,
  type Api,
  type Finding,
  type CaseDetail,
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

// IDs are opaque. A single-line input would silently remove pasted line breaks.
function identifier(data: FormData, key: 'snapshotId' | 'paymentId' | 'allocationId') {
  const value = String(data.get(key) ?? '')
  if (/[\r\n\0]/.test(value)) throw Error('Введите ID без переносов строк и нулевых символов.')
  if (!value.trim()) throw Error('Заполните все обязательные поля.')
  return value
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

type Approval = {
  termId: string
  snapshotId: string
  period: string
  contractId: string
  versionId: string
  document: string
  quote: string
  status: 'APPROVED' | 'PENDING'
}

function TermReview({
  api,
  item,
  proposal,
}: {
  api: Api
  item: NonNullable<ReturnType<typeof draft>>
  proposal: ReturnType<typeof extraction>
}) {
  const path = 'contract-terms/' + item.id + '/approval'
  const [record, setRecord] = useState<Approval>()
  const [error, setError] = useState('')
  const [retry, setRetry] = useState(0)
  const [saved, setSaved] = useState(false)
  useEffect(() => {
    let active = true
    setError('')
    api<Approval>(path)
      .then((value) => {
        if (active) setRecord(value)
      })
      .catch((e) => {
        if (active) setError(e instanceof Error ? e.message : 'Не удалось проверить статус тарифа.')
      })
    return () => {
      active = false
    }
  }, [api, path, retry])

  if (error)
    return (
      <>
        <p role="alert">{error}</p>
        <button className="secondary" onClick={() => setRetry((n) => n + 1)}>
          Проверить ещё раз
        </button>
      </>
    )
  if (!record) return <p role="status">Проверяем статус тарифа…</p>
  const label = [record.snapshotId, record.contractId, record.versionId].join(' · ')
  if (
    record.termId !== item.id ||
    record.document !== item.file ||
    record.quote !== item.quote ||
    (proposal?.label && proposal.label !== label) ||
    !['PENDING', 'APPROVED'].includes(record.status)
  )
    return <p role="alert">Данные не совпадают с черновиком на сервере. Проверьте исходный JSON.</p>

  if (record.status === 'APPROVED')
    return (
      <div className="stack" role="status">
        <strong>{label}</strong>
        <p className="success">
          {saved ? 'Тариф утверждён' : 'Тариф уже утверждён'} · {item.id}
        </p>
        <p>
          Если после утверждения сверка ещё не запускалась, попросите аналитика открыть раздел «Сверка» и
          запустить расчёт за {record.period} для снимка {record.snapshotId}.
        </p>
      </div>
    )

  return (
    <div className="stack">
      <strong>{label} · Ожидает утверждения</strong>
      <small>
        {record.document} · {item.id} · версия {item.version}
      </small>
      {proposal?.terms && (
        <>
          <strong>Предложение mock</strong>
          <small>SHA-256 · {proposal.hash}</small>
          <p>{proposal.terms}</p>
          <blockquote>{proposal.dates}</blockquote>
        </>
      )}
      <blockquote>{record.quote}</blockquote>
      <Action
        submit={async (data) => {
          try {
            await api(path, { expectedVersion: item.version, reason: field(data, 'reason') })
            setSaved(true)
          } catch (e) {
            // Another tab or another draft of the same version won the race.
            if (!(e instanceof ApiError && e.status === 409 && e.detail === 'ALREADY_APPROVED')) throw e
          }
          setRecord({ ...record, status: 'APPROVED' })
        }}
      >
        {reason()}
        <button>Утвердить тариф</button>
      </Action>
    </div>
  )
}

export function Terms({ api }: { api: Api }) {
  const [text, setText] = useState('')
  const item = draft(text)
  const proposal = extraction(text)
  return (
    <section className="panel narrow">
      <FileCheck2 />
      <h2>Проверка тарифа</h2>
      <p>
        Вставьте JSON из команды extract или draft. Сверьте данные с выводом inspect и оригиналом договора до
        утверждения.
      </p>
      <label>
        <span id="draft-label">Черновик JSON</span>
        <textarea
          aria-labelledby="draft-label"
          rows={4}
          value={text}
          onChange={(e) => setText(e.target.value)}
        />
      </label>
      {text && !item && (
        <p role="alert">
          {proposal?.warning ? proposal.warning + ' Черновик не создан.' : 'Проверьте JSON черновика.'}
        </p>
      )}
      {item && <TermReview key={item.id} api={api} item={item} proposal={proposal} />}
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
                upload ? data : { period, snapshotId: identifier(data, 'snapshotId') },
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
              <div className="id-field">
                <label htmlFor="snapshotId">ID снимка</label>
                <textarea
                  id="snapshotId"
                  rows={1}
                  name="snapshotId"
                  defaultValue="DEMO-2026-11"
                  required
                  onChange={() => (key.current = crypto.randomUUID())}
                />
              </div>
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

const sourceNames: Record<string, string> = {
  'contracts.csv': 'Условия договора',
  'coverage.csv': 'Полнота выгрузки',
  'service_events.csv': 'Услуга',
  'invoices.csv': 'Счёт',
  'payments.csv': 'Платёж',
}

function Evidence({ api, id, source }: { api: Api; id: string; source: string }) {
  const [file, row] = source.split(' · ')
  const label = sourceNames[file] ? sourceNames[file] + ' · строка ' + row : 'Цитата договора'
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
        <strong>{label}</strong>
        <small>{file.startsWith('contracts/') ? source : file}</small>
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

type InvestigationReport = {
  findingId: string
  revisionId: string
  stale: boolean
  conclusion: {
    status: 'SUPPORTED' | 'INCONCLUSIVE'
    summary: string
    evidence_ids: string[]
    unresolved_questions: string[]
    suggested_review: string
  }
}

function Investigation({ api, item }: { api: Api; item: Finding }) {
  const task = useTask()
  const key = useRef(crypto.randomUUID())
  const [result, set] = useState<InvestigationReport['conclusion']>()
  const [jobId, remember] = useState('')
  const active = useRef(true)
  useEffect(() => {
    active.current = true
    return () => { active.current = false }
  }, [])

  async function investigate() {
    set(undefined)
    const job = await api<Job>('findings/' + item.id + '/investigations', undefined, key.current)
    remember(job.id)
    const path = 'jobs/' + job.id
    let state = job.status
    const deadline = Date.now() + 70000
    while (state === 'PENDING' || state === 'RUNNING') {
      if (Date.now() >= deadline) throw Error('Задание ещё выполняется. Запросите результат повторно.')
      await new Promise(resolve => setTimeout(resolve, 600))
      if (!active.current) return
      state = (await api<Job>(path)).status
    }
    if (state !== 'SUCCEEDED') {
      key.current = crypto.randomUUID()
      throw Error('Расследование не завершилось. Проверьте источники вручную.')
    }
    const report = await api<InvestigationReport>(path + '/investigation')
    if (report.stale || report.findingId !== item.id || report.revisionId !== item.revisionId)
      throw Error('Дело изменилось. Откройте его заново из сводки.')
    if (!report.conclusion.evidence_ids.every(id => item.evidenceIds.includes(id)))
      throw Error('Не удалось проверить ссылки. Сверьте источники вручную.')
    set(report.conclusion)
    key.current = crypto.randomUUID()
  }

  return (
    <section className="panel">
      <h2>Расследование</h2>
      <p>Локальная имитация модели. Проверка не меняет суммы и статус дела.</p>
      <button disabled={task.busy} onClick={() => void task.run(investigate)}>
        {task.busy ? 'Проверяем источники…' : 'Запустить расследование'}
      </button>
      {task.alert}
      {result && (
        <div role="status">
          <h3>{result.status === 'SUPPORTED' ? 'Расхождение обосновано' : 'Нужна ручная проверка'}</h3>
          <p>{result.summary}</p>
          {result.unresolved_questions.map(q => <p key={q}>{q}</p>)}
          <p>{result.suggested_review}</p>
          {result.evidence_ids.length > 0 && (
            <p>Источники по списку доказательств — {result.evidence_ids.map(id => item.evidenceIds.indexOf(id) + 1).join(', ')}</p>
          )}
        </div>
      )}
      {jobId && <p><small>Задание · {jobId}</small></p>}
    </section>
  )
}

export function Detail({ item, role, api, done }: { item: CaseDetail; role: Role; api: Api; done: (message: string) => void }) {
  const [decision, choose] = useState('CONFIRM')
  const review = item.status === 'CANDIDATE'
  const receipt = ['CONFIRMED', 'PARTIALLY_RECOVERED'].includes(item.status)
  const key = useRef(crypto.randomUUID())
  return (
    <div className="detail">
      <section className="panel">
        <Badge status={item.status} />
        <h2>Договор {item.contractId}</h2>
        <div className="calculation">
          <small>{item.period} · без НДС</small>
          <div>Начислено по тарифу <strong>{money(item.breakdown.expected)}</strong></div>
          <div>Активные счета <strong>− {money(item.breakdown.invoiced)}</strong></div>
          <div>Расхождение <strong>{money(item.potential)}</strong></div>
        </div>
        <small>
          Дело · {item.id}
          <br />
          Ревизия · {item.revisionId}
          <br />
          Версия · {item.rowVersion}
        </small>
        <h3>Доказательства ({item.evidenceIds.length})</h3>
        <div className="sources">
          {item.evidenceIds.map((id, index) => (
            <Evidence key={id} api={api} id={id} source={item.breakdown.sources[index]} />
          ))}
        </div>
      </section>
      {role === 'ANALYST' && review && <Investigation key={item.revisionId} api={api} item={item} />}
      {role === 'CONTROLLER' && (review || receipt) && (
        <section className="panel">
          <h2>{review ? 'Решение по находке' : 'Учёт поступления'}</h2>
          {review && <p>Сверьте тариф и счета. Можно подтвердить часть расхождения или всю сумму до {money(item.potential)}.</p>}
          <Action
            submit={async (data) => {
              const common = { expectedVersion: item.rowVersion, reason: field(data, 'reason') }
              const value = field(data, 'amount')
              const path = 'findings/' + item.id
              const entered = review && decision === 'REJECT' ? '0.00' : amount(value)
              const result = review
                ? await api<Finding>(path + '/review', { ...common, decision, confirmedAmount: entered })
                : await api<Finding>(
                  path + '/recoveries',
                  {
                    ...common,
                    paymentId: identifier(data, 'paymentId'),
                    allocationId: identifier(data, 'allocationId'),
                    amount: entered,
                  },
                  key.current,
                )
              const action = review ? 'Сумма решения' : 'Учтено поступление'
              done([result.contractId, statuses[result.status], action + ' ' + money(entered)].join(' · '))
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
                  <textarea rows={1} name="paymentId" required />
                </label>
                <label>
                  ID распределения
                  <textarea rows={1} name="allocationId" required />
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
