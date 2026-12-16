import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import {
  Activity,
  ArrowLeft,
  ArrowRight,
  BadgeCheck,
  ChartNoAxesCombined,
  ChevronRight,
  RussianRuble,
  CirclePause,
  Download,
  FileCheck2,
  Files,
  LayoutDashboard,
  LogOut,
  RefreshCw,
  Search,
  ShieldCheck,
  Wallet,
  type LucideIcon,
} from 'lucide-react'
import {
  ApiError,
  client,
  roles,
  money,
  type Api,
  type Dashboard,
  type Finding,
  type List,
  type Role,
} from './api.ts'
import { Badge, Detail, Jobs, statuses, Terms, useTask } from './workflow'
import './style.css'

function Brand() {
  return (
    <div className="brand">
      <i>
        <ChartNoAxesCombined />
      </i>
      Revenue Recovery
    </div>
  )
}

type Session = { role: Role; api: Api }
function Login({ enter }: { enter: (s: Session) => void }) {
  const task = useTask()
  return (
    <main className="welcome">
      <article>
        <div className="cover">
          <Brand />
          <div>
            <small>ФИНАНСОВЫЙ КОНТРОЛЬ</small>
            <h1>
              Сверка
              <br />
              начислений
            </h1>
            <p>Проверяйте расхождения между условиями договора, оказанными услугами и счетами.</p>
          </div>
          <svg viewBox="0 0 520 230" aria-hidden="true">
            {Array.from({ length: 28 }, (_, i) => (
              <path
                key={i}
                fill="none"
                stroke="#64edc2"
                opacity={1 - i / 32}
                d={
                  'M-10 ' +
                  (160 + i * 3) +
                  ' C175 ' +
                  (175 - i * 3) +
                  ' 162 ' +
                  (25 + i * 7) +
                  ' 295 ' +
                  (84 + i * 5) +
                  ' S461 ' +
                  (10 + i * 8) +
                  ' 540 ' +
                  (8 + i * 6)
                }
              />
            ))}
          </svg>
        </div>
        <form
          onSubmit={(e) => {
            e.preventDefault()
            const token = String(new FormData(e.currentTarget).get('token')).trim()
            void task.run(async () => {
              const role = token.split('-')[0] as Role
              if (!Object.hasOwn(roles, role)) throw Error('Введите токен из локального стенда.')
              const api = client(token)
              if (role === 'ADMIN') {
                // A missing job is the expected authenticated response on a new database.
                try {
                  await api('jobs/00000000-0000-0000-0000-000000000000')
                } catch (e) {
                  if (!(e instanceof ApiError && e.status === 404)) throw e
                }
              } else await api('dashboard?period=2026-11')
              enter({ role, api })
            })
          }}
        >
          <span className="demo">
            <Activity /> DEMO · Синтетические данные
          </span>
          <h2>Вход в систему</h2>
          <p>Используйте токен своей роли на локальном стенде.</p>
          <label>
            Токен доступа
            <input type="password" name="token" autoComplete="off" placeholder="Вставьте токен" required />
          </label>
          {task.alert}
          <button disabled={task.busy}>
            Войти <ArrowRight />
          </button>
          <small>
            <ShieldCheck />
            Токен хранится только до обновления страницы.
          </small>
        </form>
      </article>
    </main>
  )
}

function Metric({ name, value, icon: Icon }: { name: string; value: string; icon: LucideIcon }) {
  return (
    <div className="metric">
      <div>
        <Icon />
        {name}
      </div>
      <strong>{value}</strong>
    </div>
  )
}

function Overview({ api, period, open }: { api: Api; period: string; open: (f: Finding) => void }) {
  const [results, set] = useState<[Dashboard, List]>()
  const [q, search] = useState('')
  const [status, filter] = useState('')
  const task = useTask()
  useEffect(() => {
    void task.run(async () =>
      set(
        await Promise.all([
          api<Dashboard>('dashboard?period=' + period),
          api<List>('findings?period=' + period),
        ]),
      ),
    )
  }, [api, period])
  if (!results) return task.alert || <p role="status">Загружаем сводку…</p>
  const [d, list] = results
  const rows = list.items.filter(
    (f) => (!status || status === f.status) && f.contractId.toLowerCase().includes(q.trim().toLowerCase()),
  )
  return (
    <>
      <div className="metrics">
        <Metric icon={RussianRuble} name="На проверке" value={money(d.potential)} />
        <Metric icon={BadgeCheck} name="Подтверждено" value={money(d.confirmed)} />
        <Metric icon={Wallet} name="Возвращено" value={money(d.recovered)} />
        <Metric icon={CirclePause} name="Заблокировано" value={String(d.blockedCount)} />
      </div>
      <div className="notes">
        <small>Месяц оказания услуг · без НДС · показатели не суммируются</small>
        <a
          download={'dashboard-' + period + '.json'}
          href={'data:application/json;charset=utf-8,' + encodeURIComponent(JSON.stringify(d, null, 2))}
        >
          <Download />
          Скачать JSON
        </a>
      </div>
      <section className="panel">
        <div className="filters">
          <h2>
            Находки{' '}
            <sup>
              {rows.length}
              {list.truncated ? '+' : ''}
            </sup>
          </h2>
          <label className="search">
            <Search />
            <input
              aria-label="Поиск договора"
              placeholder="Найти договор"
              value={q}
              onChange={(e) => search(e.target.value)}
            />
          </label>
          <select aria-label="Статус" value={status} onChange={(e) => filter(e.target.value)}>
            <option value="">Все статусы</option>
            {Object.entries(statuses).map(([k, v]) => (
              <option key={k} value={k}>
                {v}
              </option>
            ))}
          </select>
        </div>
        {list.truncated && (
          <p>Поиск и фильтры применяются к первым 100 находкам. Сводка учитывает все дела.</p>
        )}
        <div className="row head">
          <span>Договор</span>
          <span>Статус</span>
          <span>Расхождение</span>
          <span>Источники</span>
        </div>
        {rows.map((f) => (
          <button
            key={f.id}
            className="row"
            disabled={task.busy}
            onClick={() => void task.run(async () => open(await api<Finding>('findings/' + f.id)))}
          >
            <strong>{f.contractId}</strong>
            <Badge status={f.status} />
            <strong>{money(f.potential)}</strong>
            <span>
              <Files />
              {f.evidenceIds.length}
            </span>
            <ChevronRight />
          </button>
        ))}
        {task.alert}
        {!rows.length && (
          <div className="empty">
            <Files />
            <h3>{list.items.length ? 'Совпадений нет' : 'Нет находок за этот месяц'}</h3>
            <p>
              {list.items.length
                ? 'Измените фильтры.'
                : 'Проверьте период, подтверждение тарифов и статус сверки.'}
            </p>
          </div>
        )}
      </section>
    </>
  )
}

function Workspace({ session, exit }: { session: Session; exit: () => void }) {
  const { api, role } = session
  const [page, go] = useState(role === 'ADMIN' ? 'jobs' : 'overview')
  const [period, month] = useState('2026-11')
  const [version, refresh] = useState(0)
  const [item, open] = useState<Finding>()
  const [saved, notice] = useState(false)
  const tabs: [string, string, LucideIcon][] = []
  if (role !== 'ADMIN') tabs.push(['overview', 'Сводка', LayoutDashboard])
  if (role === 'CONTROLLER') tabs.push(['terms', 'Тарифы', FileCheck2])
  else tabs.push(['jobs', role === 'ADMIN' ? 'Импорт' : role === 'ANALYST' ? 'Сверка' : 'Задания', Files])
  function navigate(id: string) {
    go(id)
    open(undefined)
    notice(false)
  }
  return (
    <div className="shell">
      <aside>
        <Brand />
        <nav>
          {tabs.map(([id, text, Icon]) => (
            <button key={id} aria-current={page === id ? 'page' : undefined} onClick={() => navigate(id)}>
              <Icon />
              {text}
            </button>
          ))}
        </nav>
        <div className="account">
          <div>
            <small>DEMO</small>
            {roles[role]}
          </div>
          <button aria-label="Выйти" onClick={exit}>
            <LogOut />
          </button>
        </div>
      </aside>
      <main>
        <header>
          <div>
            <small>СИНТЕТИЧЕСКИЕ ДАННЫЕ</small>
            <h1>{item ? 'Карточка находки' : tabs.find((t) => t[0] === page)?.[1]}</h1>
          </div>
          {item ? (
            <button className="secondary" onClick={() => navigate('overview')}>
              <ArrowLeft />К сводке
            </button>
          ) : (
            (page === 'overview' || role === 'ANALYST') && (
              <div className="tools">
                <input
                  aria-label="Месяц услуг"
                  type="month"
                  value={period}
                  min="0001-01"
                  max="9999-12"
                  onChange={(e) => {
                    if (e.target.value && e.target.validity.valid) {
                      month(e.target.value)
                      notice(false)
                    }
                  }}
                />
                {page === 'overview' && (
                  <button
                    className="secondary"
                    aria-label="Обновить"
                    onClick={() => {
                      refresh(version + 1)
                      notice(false)
                    }}
                  >
                    <RefreshCw />
                  </button>
                )}
              </div>
            )
          )}
        </header>
        {saved && (
          <p role="status" className="success">
            Изменения сохранены
          </p>
        )}
        {item ? (
          <Detail
            {...session}
            item={item}
            done={() => {
              navigate('overview')
              notice(true)
            }}
          />
        ) : page === 'overview' ? (
          <Overview
            key={period + ':' + version}
            api={api}
            period={period}
            open={(f) => {
              notice(false)
              open(f)
            }}
          />
        ) : page === 'jobs' ? (
          <Jobs key={period} {...session} period={period} />
        ) : (
          <Terms api={api} />
        )}
      </main>
    </div>
  )
}

function App() {
  const [session, set] = useState<Session>()
  return session ? <Workspace session={session} exit={() => set(undefined)} /> : <Login enter={set} />
}
createRoot(document.getElementById('root')!).render(<App />)
