import { FormEvent, useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'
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
  const signingIn = mode === 'login'

  return (
    <div className="auth">
      <div className="stub-top cut-b">
        <h1>{signingIn ? 'Log in' : 'Sign up'}</h1>
        <p>{signingIn ? 'Log in to hold seats and see your tickets.' : 'Create an account to hold seats and keep your tickets in one place.'}</p>
      </div>
      <div className="stub-bottom cut-t">
        <form onSubmit={submit} className="form">
          {!signingIn && (
            <label className="field">Name<input value={name} onChange={e => setName(e.target.value)} autoComplete="name" required /></label>
          )}
          <label className="field">Email<input type="email" value={email} onChange={e => setEmail(e.target.value)} autoComplete="email" required /></label>
          <label className="field">Password<input type="password" value={password} onChange={e => setPassword(e.target.value)} minLength={6} autoComplete={signingIn ? 'current-password' : 'new-password'} required /></label>
          {!signingIn && organiserSignup && (
            <label className="field">Account type
              <select value={role} onChange={e => setRole(e.target.value)}>
                <option value="USER">Buyer</option>
                <option value="ORGANISER">Event organiser</option>
              </select>
            </label>
          )}
          {err && <div className="note note-err" role="alert"><p>{err}</p></div>}
          <button className="btn btn-block" disabled={busy}>{busy ? 'Please wait…' : signingIn ? 'Log in' : 'Create account'}</button>
        </form>
        <p className="auth-switch">
          {signingIn ? 'New here?' : 'Already have an account?'}{' '}
          <button type="button" className="btn btn-quiet" onClick={() => setMode(signingIn ? 'register' : 'login')}>
            {signingIn ? 'Create an account' : 'Log in'}
          </button>
        </p>
        {showDemo && (
          <div className="demo-logins">
            <span>Demo accounts:</span>
            <button type="button" className="btn btn-quiet btn-sm" onClick={() => demo('user@demo.com')}>Buyer</button>
            <button type="button" className="btn btn-quiet btn-sm" onClick={() => demo('organiser@demo.com')}>Organiser</button>
            <button type="button" className="btn btn-quiet btn-sm" onClick={() => demo('admin@demo.com')}>Admin</button>
          </div>
        )}
      </div>
    </div>
  )
}
