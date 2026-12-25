import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import SessionsCard from '../components/SessionsCard';

vi.mock('../services/apiClient', () => ({ default: { get: vi.fn(), delete: vi.fn() } }));

import apiClient from '../services/apiClient';

const SESSIONS = [
  { id: 'a', ip: '10.0.0.1', userAgent: 'Mozilla/5.0 (Windows NT 10.0) Gecko/20100101 Firefox/140.0', lastUsedAt: '2025-01-02T10:00:00Z' },
  { id: 'b', ip: null, userAgent: null, lastUsedAt: '2025-01-01T10:00:00Z' },
];

describe('SessionsCard', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiClient.get.mockResolvedValue({ data: SESSIONS });
  });

  it('lists the sessions with a readable device name', async () => {
    render(<SessionsCard />);
    expect(await screen.findByText('Firefox on Windows')).toBeInTheDocument();
    expect(screen.getByText('Unknown device')).toBeInTheDocument();
  });

  it.each([
    ['closes a session', () => apiClient.delete.mockResolvedValueOnce({})],
    ['removes a session that was already closed', () => apiClient.delete.mockRejectedValueOnce({ response: { status: 404 } })],
  ])('%s', async (_, reply) => {
    reply();
    render(<SessionsCard />);
    fireEvent.click(await screen.findByRole('button', { name: /firefox on windows/i }));

    await waitFor(() => expect(screen.queryByText('Firefox on Windows')).not.toBeInTheDocument());
    expect(apiClient.delete).toHaveBeenCalledWith('/api/v1/users/me/sessions/a');
    expect(screen.getByText('Unknown device')).toBeInTheDocument();
  });

  it('keeps the session on the list when closing it fails', async () => {
    apiClient.delete.mockRejectedValueOnce({ response: { status: 500 } });
    render(<SessionsCard />);
    fireEvent.click(await screen.findByRole('button', { name: /firefox on windows/i }));

    expect(await screen.findByText('Failed to close the session')).toBeInTheDocument();
    expect(screen.getByText('Firefox on Windows')).toBeInTheDocument();
  });
});
