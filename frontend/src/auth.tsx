import { createContext, useContext, useState, ReactNode } from 'react'
import { api, User } from './api'

type AuthCtx = {
  user: User | null
  login: (email: string, password: string) => Promise<void>
  register: (name: string, email: string, password: string, role: string) => Promise<void>
  logout: () => void
}

const Ctx = createContext<AuthCtx>(null as any)
export const useAuth = () => useContext(Ctx)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<User | null>(() => {
    try { return JSON.parse(localStorage.getItem('user') || 'null') } catch { return null }
  })

  const store = (r: { token: string; user: User }) => {
    localStorage.setItem('token', r.token)
    localStorage.setItem('user', JSON.stringify(r.user))
    setUser(r.user)
  }

  const value: AuthCtx = {
    user,
    login: async (email, password) => store(await api('/auth/login', { body: { email, password } })),
    register: async (name, email, password, role) => store(await api('/auth/register', { body: { name, email, password, role } })),
    logout: () => {
      localStorage.removeItem('token')
      localStorage.removeItem('user')
      setUser(null)
    },
  }
  return <Ctx.Provider value={value}>{children}</Ctx.Provider>
}
