import { FormEvent, useCallback, useEffect, useMemo, useState } from 'react'
import { api } from '../api'

type AuditRow = { id: number; eventType: string; aggregateId: string; eventId: string; payload: string; createdAt: string }
type UserRow = { id: string; email: string; name: string; role: string; createdAt: string }

function Audit() {
  const [rows, setRows] = useState<AuditRow[]>([])
  const [type, setType] = useState('All')
  const load = useCallback(() => api<AuditRow[]>('/admin/audit?limit=200').then(setRows).catch(() => {}), [])
  useEffect(() => {
    load()
    const t = setInterval(load, 5000)
    return () => clearInterval(t)
  }, [load])
  const types = useMemo(() => ['All', ...Array.from(new Set(rows.map(r => r.eventType))).sort()], [rows])
  const shown = type === 'All' ? rows : rows.filter(r => r.eventType === type)
  return (
    <div className="panel">
      <div className="dash-head" style={{ marginBottom: 12 }}>
        <div>
          <h2>Audit trail</h2>
          <p className="muted small" style={{ margin: 0 }}>Every change in the system, recorded from the event stream.</p>
        </div>
        <label className="field" style={{ minWidth: 220 }}>Show
          <select value={type} onChange={e => setType(e.target.value)}>
            {types.map(t => <option key={t}>{t}</option>)}
          </select>
        </label>
      </div>
      <div className="scroll">
        <table className="table">
          <thead><tr><th>Number</th><th>What happened</th><th>Details</th><th>Time</th></tr></thead>
          <tbody>
            {shown.map(r => (
              <tr key={r.id}>
                <td>{r.id}</td>
                <td><b>{r.eventType}</b></td>
                <td className="wrap">{r.payload.length > 110 ? r.payload.slice(0, 110) + '…' : r.payload}</td>
                <td>{new Date(r.createdAt).toLocaleTimeString()}</td>
              </tr>
            ))}
            {shown.length === 0 && <tr><td colSpan={4} className="muted">Nothing recorded yet.</td></tr>}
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
      setMsg({ ok: true, text: `Created an organiser account for ${f.email}.` })
      setF({ name: '', email: '', password: '' })
      load()
    } catch (x: any) { setMsg({ ok: false, text: x.message }) }
  }

  return (
    <div className="org-layout">
      <form className="panel form" onSubmit={submit}>
        <h2>Add an organiser</h2>
        <p className="muted small">Organisers can create events, watch sales and check tickets in at the door.</p>
        <label className="field">Name<input value={f.name} onChange={e => setF({ ...f, name: e.target.value })} required /></label>
        <label className="field">Email<input type="email" value={f.email} onChange={e => setF({ ...f, email: e.target.value })} required /></label>
        <label className="field">Temporary password<input type="password" minLength={6} value={f.password} onChange={e => setF({ ...f, password: e.target.value })} required /></label>
        {msg && <div className={`note ${msg.ok ? 'note-ok' : 'note-err'}`} role="status"><p>{msg.text}</p></div>}
        <button className="btn">Create organiser</button>
      </form>
      <div className="panel">
        <h2 style={{ marginBottom: 10 }}>Everyone ({users.length})</h2>
        <div className="scroll">
          <table className="table">
            <thead><tr><th>Name</th><th>Email</th><th>Role</th></tr></thead>
            <tbody>
              {users.map(u => <tr key={u.id}><td>{u.name}</td><td>{u.email}</td><td>{u.role.toLowerCase()}</td></tr>)}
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
      <div className="page-head"><h1>Admin</h1></div>
      <div className="tabs" role="tablist">
        <button role="tab" aria-selected={tab === 'audit'} className={tab === 'audit' ? 'on' : ''} onClick={() => setTab('audit')}>Audit trail</button>
        <button role="tab" aria-selected={tab === 'users'} className={tab === 'users' ? 'on' : ''} onClick={() => setTab('users')}>People</button>
      </div>
      {tab === 'audit' ? <Audit /> : <Users />}
    </>
  )
}
