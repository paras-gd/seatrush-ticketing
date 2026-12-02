import { Link, NavLink, Navigate, Route, Routes, useNavigate } from 'react-router-dom'
import { useAuth } from './auth'
import Events from './pages/Events'
import EventDetail from './pages/EventDetail'
import Login from './pages/Login'
import Tickets from './pages/Tickets'
import Organiser from './pages/Organiser'
import Admin from './pages/Admin'

function Nav() {
  const { user, logout } = useAuth()
  const nav = useNavigate()
  return (
    <header className="site-header">
      <div className="site-header__inner">
        <Link to="/" className="brand"><span className="brand-mark" aria-hidden="true" />SeatRush</Link>
        <nav className="site-nav" aria-label="Main">
          <NavLink to="/" end>Events</NavLink>
          {user && <NavLink to="/tickets">My tickets</NavLink>}
          {user && (user.role === 'ORGANISER' || user.role === 'ADMIN') && <NavLink to="/organiser">Organiser</NavLink>}
          {user && user.role === 'ADMIN' && <NavLink to="/admin">Admin</NavLink>}
        </nav>
        <div className="site-user">
          {user ? (
            <>
              <span>{user.name}</span>
              <button className="btn btn-secondary btn-sm" onClick={() => { logout(); nav('/') }}>Log out</button>
            </>
          ) : (
            <Link to="/login" className="btn btn-secondary btn-sm">Log in</Link>
          )}
        </div>
      </div>
    </header>
  )
}

function RequireAuth({ children, organiser, admin }: { children: JSX.Element; organiser?: boolean; admin?: boolean }) {
  const { user } = useAuth()
  if (!user) return <Navigate to="/login" replace />
  if (organiser && user.role === 'USER') return <Navigate to="/" replace />
  if (admin && user.role !== 'ADMIN') return <Navigate to="/" replace />
  return children
}

export default function App() {
  return (
    <>
      <a href="#main" className="skip">Skip to content</a>
      <Nav />
      <main id="main" className="container">
        <Routes>
          <Route path="/" element={<Events />} />
          <Route path="/events/:id" element={<EventDetail />} />
          <Route path="/login" element={<Login />} />
          <Route path="/tickets" element={<RequireAuth><Tickets /></RequireAuth>} />
          <Route path="/organiser" element={<RequireAuth organiser><Organiser /></RequireAuth>} />
          <Route path="/admin" element={<RequireAuth admin><Admin /></RequireAuth>} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </main>
    </>
  )
}
