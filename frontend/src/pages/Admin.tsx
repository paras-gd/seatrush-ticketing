import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react'
import { api } from '../api'

type AuditRow = { id: number; eventType: string; aggregateId: string; eventId: string; payload: string; createdAt: string }
type UserRow = { id: string; email: string; name: string; role: string; createdAt: string }

function Audit() {
  const [rows, setRows] = useState<AuditRow[]>([])
  const [type, setType] = useState('ALL')
  const load = useCallback(() => api<AuditRow[]>('/admin/audit?limit=200').then(setRows).catch(() => {}), [])
  useEffect(() => {
    load()
    const t = setInterval(load, 5000)
    return () => clearInterval(t)
  }, [load])
  const types = useMemo(() => ['ALL', ...Array.from(new Set(rows.map(r => r.eventType))).sort()], [rows])
  const shown = type === 'ALL' ? rows : rows.filter(r => r.eventType === type)
  return (
    <div className="card">
      <div className="row-between">
        <h3>Audit trail <span className="muted small">(every state change, from the Kafka event stream)</span></h3>
        <select value={type} onChange={e => setType(e.target.value)}>
          {types.map(t => <option key={t}>{t}</option>)}
        </select>
      </div>
      <div className="scroll">
        <table>
          <thead><tr><th>#</th><th>Type</th><th>Details</th><th>Time</th></tr></thead>
          <tbody>
            {shown.map(r => (
              <tr key={r.id}>
                <td>{r.id}</td>
                <td><span className="badge confirmed">{r.eventType}</span></td>
                <td><code className="wrap">{r.payload.length > 110 ? r.payload.slice(0, 110) + '…' : r.payload}</code></td>
                <td>{new Date(r.createdAt).toLocaleTimeString()}</td>
              </tr>
            ))}
            {shown.length === 0 && <tr><td colSpan={4} className="muted">No events yet.</td></tr>}
          </tbody>
        </table>
      </div>
    </div>
  )
}

function Users() {
  const [users, setUsers] = useState<UserRow[]>([])
  const [f, setF] = useState({ name: '', email: '', password: '' })
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null)
  const load = useCallback(() => api<UserRow[]>('/admin/users').then(setUsers).catch(() => {}), [])
  useEffect(() => { load() }, [load])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setMsg(null)
    try {
      await api('/admin/organisers', { body: f })
      setMsg({ ok: true, text: `Organiser account created for ${f.email}` })
      setF({ name: '', email: '', password: '' })
      load()
    } catch (x: any) { setMsg({ ok: false, text: x.message }) }
  }

  return (
    <div className="org-layout">
      <form className="card form" onSubmit={submit}>
        <h3>Create organiser account</h3>
        <p className="muted small">Organisers can create events, see sales dashboards and check tickets in at the door.</p>
        <label>Name<input value={f.name} onChange={e => setF({ ...f, name: e.target.value })} required /></label>
        <label>Email<input type="email" value={f.email} onChange={e => setF({ ...f, email: e.target.value })} required /></label>
        <label>Temporary password<input type="password" minLength={6} value={f.password} onChange={e => setF({ ...f, password: e.target.value })} required /></label>
        {msg && <div className={`alert ${msg.ok ? 'ok' : 'err'}`}>{msg.text}</div>}
        <button className="btn">Create organiser</button>
      </form>
      <div className="card">
        <h3>All users ({users.length})</h3>
        <div className="scroll">
          <table>
            <thead><tr><th>Name</th><th>Email</th><th>Role</th></tr></thead>
            <tbody>
              {users.map(u => <tr key={u.id}><td>{u.name}</td><td>{u.email}</td><td><span className="badge confirmed">{u.role}</span></td></tr>)}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}

export default function Admin() {
  const [tab, setTab] = useState<'audit' | 'users'>('audit')
  return (
    <>
      <h1>Admin</h1>
      <div className="tabs">
        <button className={tab === 'audit' ? 'on' : ''} onClick={() => setTab('audit')}>Audit trail</button>
        <button className={tab === 'users' ? 'on' : ''} onClick={() => setTab('users')}>Users &amp; organisers</button>
      </div>
      {tab === 'audit' ? <Audit /> : <Users />}
    </>
  )
}
