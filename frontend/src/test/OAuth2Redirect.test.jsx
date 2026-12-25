import { StrictMode } from 'react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, waitFor } from '@testing-library/react';
import App from '../App';

vi.mock('../services/apiClient', () => ({
  default: { get: vi.fn(), post: vi.fn() },
}));

import apiClient from '../services/apiClient';

const jwt = `h.${btoa(JSON.stringify({ sub: 'alice', role: 'USER', exp: Date.now() }))}.s`;

function openRedirect(query) {
  window.history.pushState({}, '', `/oauth2/redirect${query}`);
  render(<StrictMode><App /></StrictMode>);
}

describe('OAuth2 redirect', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.resetAllMocks();
    apiClient.get.mockReturnValue(new Promise(() => {}));
  });

  it('exchanges the one-time code exactly once', async () => {
    apiClient.post.mockResolvedValue({ data: { token: jwt, refreshToken: 'rt' } });
    openRedirect('?code=abc');

    await waitFor(() => expect(localStorage.getItem('jwt')).toBe(jwt));
    expect(localStorage.getItem('refreshToken')).toBe('rt');
    expect(apiClient.post).toHaveBeenCalledTimes(1);
    expect(apiClient.post).toHaveBeenCalledWith('/api/v1/auth/oauth2/exchange', { code: 'abc' });
    expect(window.location.search).toBe('');
  });

  it('ignores a token placed in the URL', async () => {
    openRedirect(`?token=${jwt}`);

    await waitFor(() => expect(window.location.pathname).toBe('/login'));
    expect(localStorage.getItem('jwt')).toBeNull();
  });

  it('returns to login when the code is rejected', async () => {
    apiClient.post.mockRejectedValue(new Error('401'));
    openRedirect('?code=used');

    await waitFor(() => expect(window.location.pathname).toBe('/login'));
    expect(localStorage.getItem('jwt')).toBeNull();
  });
});
