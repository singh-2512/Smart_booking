/**
 * Resource discovery (Part B3 screen 1). Phase 1 only provides the page frame;
 * the catalogue is connected to GET /api/v1/resources in UI-T003, once the
 * backend endpoint exists (RES-T004). No placeholder data is rendered.
 */
export function ResourcesPage() {
  return (
    <section aria-labelledby="resources-title">
      <h1 id="resources-title">Find a space</h1>
      <p>Meeting rooms, coworking desks and sports facilities you can book.</p>
    </section>
  );
}
