import { NavLink, Outlet } from 'react-router';
import styles from './AppShell.module.css';

/** Page frame: skip link, product header with primary navigation, main landmark. */
export function AppShell() {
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
          <nav aria-label="Primary">
            <ul className={styles.navList}>
              <li>
                <NavLink
                  to="/"
                  end
                  className={({ isActive }) => (isActive ? styles.navLinkActive : styles.navLink)}
                >
                  Spaces
                </NavLink>
              </li>
            </ul>
          </nav>
        </div>
      </header>
      <main id="main-content" className={styles.main} tabIndex={-1}>
        <Outlet />
      </main>
    </div>
  );
}
