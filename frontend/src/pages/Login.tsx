import { FormEvent, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useEffect } from 'react'
import { api } from '../api'
import { useAuth } from '../auth'

export default function Login() {
  const { login, register } = useAuth()
  const nav = useNavigate()
  const [mode, setMode] = useState<'login' | 'register'>('login')
  const [name, setName] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [role, setRole] = useState('USER')
  const [err, setErr] = useState('')
  const [busy, setBusy] = useState(false)
  const [organiserSignup, setOrganiserSignup] = useState(false)
  const [showDemo, setShowDemo] = useState(false)

  useEffect(() => {
    api<{ organiserSignup: boolean; showDemoLogins: boolean }>('/auth/config').then(c => {
      setOrganiserSignup(c.organiserSignup)
      setShowDemo(c.showDemoLogins)
      if (c.showDemoLogins) { setEmail(e => e || 'user@demo.com'); setPassword(p => p || 'password123') }
    }).catch(() => {})
  }, [])

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setErr('')
    setBusy(true)
    try {
      if (mode === 'login') await login(email, password)
      else await register(name, email, password, role)
      nav('/')
    } catch (x: any) {
      setErr(x.message)
    } finally {
      setBusy(false)
    }
  }

  const demo = (em: string) => { setMode('login'); setEmail(em); setPassword('password123') }

  return (
    <div className="auth-card card">
      <h1>{mode === 'login' ? 'Welcome back' : 'Create your account'}</h1>
      <p className="muted">{mode === 'login' ? 'Log in to book seats and see your tickets.' : 'Join to start booking.'}</p>
      <form onSubmit={submit} className="form">
        {mode === 'register' && (
          <label>Name<input value={name} onChange={e => setName(e.target.value)} required /></label>
        )}
        <label>Email<input type="email" value={email} onChange={e => setEmail(e.target.value)} required /></label>
        <label>Password<input type="password" value={password} onChange={e => setPassword(e.target.value)} minLength={6} required /></label>
        {mode === 'register' && organiserSignup && (
          <label>I am a
            <select value={role} onChange={e => setRole(e.target.value)}>
              <option value="USER">Fan / buyer</option>
              <option value="ORGANISER">Event organiser</option>
            </select>
          </label>
        )}
        {err && <div className="alert err">{err}</div>}
        <button className="btn" disabled={busy}>{busy ? 'Please wait…' : mode === 'login' ? 'Log in' : 'Sign up'}</button>
      </form>
      <p className="muted center">
        {mode === 'login' ? 'New here? ' : 'Already registered? '}
        <a href="#" onClick={e => { e.preventDefault(); setMode(mode === 'login' ? 'register' : 'login') }}>
          {mode === 'login' ? 'Create an account' : 'Log in'}
        </a>
      </p>
      {showDemo && <div className="demo">
        <span className="muted">Demo accounts:</span>
        <button className="chip" onClick={() => demo('user@demo.com')}>Fan</button>
        <button className="chip" onClick={() => demo('organiser@demo.com')}>Organiser</button>
        <button className="chip" onClick={() => demo('admin@demo.com')}>Admin</button>
      </div>}
    </div>
  )
}
