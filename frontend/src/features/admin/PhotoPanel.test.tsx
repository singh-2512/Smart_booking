import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, vi } from 'vitest';
import type { ResourceDetail, User } from '../../api/types.ts';
import { customer, mockApi, renderApp, token } from '../../tests/render.tsx';

const ID = '00000000-0000-7000-8000-000000000004';
const admin: User = { ...customer, role: 'ADMIN' };
const detail: ResourceDetail = {
  id: ID,
  name: 'Thames Room',
  description: '',
  type: 'MEETING_ROOM',
  location: 'London',
  capacity: 6,
  amenities: [],
  timezone: 'Europe/London',
  active: true,
  policy: {
    holdMinutes: 10,
    waitlistOfferMinutes: 15,
    slotMinutes: 15,
    minBookingMinutes: 30,
    maxBookingMinutes: 240,
    bookingHorizonDays: 60,
    cancellationCutoffMinutes: 0,
  },
  operatingHours: [],
  version: 3,
  photoUrl: null,
};
const withPhoto = { ...detail, photoUrl: `/media/resources/${ID}/new.png` };

afterEach(() => {
  vi.unstubAllGlobals();
});

function setup() {
  const api = mockApi((url, init) => {
    if (url.endsWith('/auth/refresh')) return { status: 200, body: token(admin) };
    if (url.endsWith(`/admin/resources/${ID}/photo`) && init?.method === 'PUT') {
      return { status: 200, body: withPhoto };
    }
    if (url.endsWith(`/admin/resources/${ID}/photo`) && init?.method === 'DELETE') {
      return { status: 200, body: detail };
    }
    if (url.endsWith(`/admin/resources/${ID}`)) return { status: 200, body: detail };
    if (url.includes(`/admin/resources/${ID}/blackouts`)) return { status: 200, body: [] };
    return undefined;
  });
  renderApp(`/admin/resources/${ID}`);
  return { api, user: userEvent.setup({ applyAccept: false }) };
}

function photoCalls(api: ReturnType<typeof mockApi>) {
  return api.fetchMock.mock.calls.filter(([input]) => (input as string).endsWith('/photo'));
}

describe('PhotoPanel', () => {
  it('refuses files of the wrong type or size before uploading', async () => {
    const { api, user } = setup();
    const input = await screen.findByLabelText('Photo file');

    await user.upload(input, new File(['<svg/>'], 'logo.svg', { type: 'image/svg+xml' }));
    expect(screen.getByText('Choose a JPEG, PNG or WebP image.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Upload photo' })).toBeDisabled();

    const big = new File([new Uint8Array(2 * 1024 * 1024 + 1)], 'big.png', { type: 'image/png' });
    await user.upload(input, big);
    expect(screen.getByText('The photo must be 2 MB or smaller.')).toBeInTheDocument();
    expect(photoCalls(api)).toHaveLength(0);
  });

  it('uploads the raw file with its own content type and shows the new photo', async () => {
    const { api, user } = setup();
    const file = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'room.png', {
      type: 'image/png',
    });

    await user.upload(await screen.findByLabelText('Photo file'), file);
    await user.click(screen.getByRole('button', { name: 'Upload photo' }));

    expect(await screen.findByText('Photo updated.')).toBeInTheDocument();
    const [, init] = photoCalls(api)[0] ?? [];
    expect(init?.method).toBe('PUT');
    expect(init?.body).toBe(file);
    expect((init?.headers as Record<string, string>)['Content-Type']).toBe('image/png');
    expect(screen.getByAltText('Current photograph of Thames Room')).toHaveAttribute(
      'src',
      withPhoto.photoUrl,
    );

    await user.click(screen.getByRole('button', { name: 'Remove photo' }));
    expect(await screen.findByText(/No photograph/)).toBeInTheDocument();
  });
});
