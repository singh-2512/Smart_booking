import { NavLink, Outlet, useNavigate } from 'react-router';
import { useAuth } from '../auth/useAuth.ts';
import styles from './AppShell.module.css';

const linkClass = ({ isActive }: { isActive: boolean }) =>
  isActive ? styles.navLinkActive : styles.navLink;

/** Page frame: skip link, product header with role-aware navigation, main landmark. */
export function AppShell() {
  const { status, user, logout } = useAuth();
  const navigate = useNavigate();
  return (
    <div className={styles.shell}>
      <a className={styles.skipLink} href="#main-content">
        Skip to main content
      </a>
      <header className={styles.header}>
        <div className={styles.headerInner}>
          <NavLink to="/" className={styles.brand}>
            Smart Booking
          </NavLink>
          <nav aria-label="Primary" className={styles.nav}>
            <ul className={styles.navList}>
              <li>
                <NavLink to="/" end className={linkClass}>
                  Spaces
                </NavLink>
              </li>
              {status === 'authenticated' ? (
                <>
                  <li>
                    <NavLink to="/bookings" className={linkClass}>
                      My bookings
                    </NavLink>
                  </li>
                  <li>
                    <NavLink to="/waitlist" className={linkClass}>
                      Waitlist
                    </NavLink>
                  </li>
                  {user?.role === 'ADMIN' ? (
                    <li>
                      <NavLink to="/admin/resources" className={linkClass}>
                        Admin
                      </NavLink>
                    </li>
                  ) : null}
                </>
              ) : null}
            </ul>
          </nav>
          <div className={styles.account}>
            {status === 'authenticated' && user ? (
              <>
                <NavLink to="/account" className={linkClass}>
                  {user.displayName}
                </NavLink>
                <button
                  type="button"
                  className={styles.signOut}
                  onClick={() => {
                    void logout().then(() => navigate('/login'));
                  }}
                >
                  Sign out
                </button>
              </>
            ) : null}
            {status === 'anonymous' ? (
              <NavLink to="/login" className={linkClass}>
                Sign in
              </NavLink>
            ) : null}
          </div>
        </div>
      </header>
      <main id="main-content" className={styles.main} tabIndex={-1}>
        <Outlet />
      </main>
    </div>
  );
}
