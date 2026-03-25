// Exact class names of AppShell.module.css, so a typo in a className fails typechecking
// (Vite's generic *.module.css typing is an index signature, which strict mode widens to
// string | undefined). Keep in sync with the stylesheet.
declare const styles: {
  readonly shell: string;
  readonly skipLink: string;
  readonly header: string;
  readonly headerInner: string;
  readonly brand: string;
  readonly nav: string;
  readonly account: string;
  readonly signOut: string;
  readonly navList: string;
  readonly navLink: string;
  readonly navLinkActive: string;
  readonly main: string;
};
export default styles;
