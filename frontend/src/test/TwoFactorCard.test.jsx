import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import TwoFactorCard from '../components/TwoFactorCard';

vi.mock('../services/apiClient', () => ({ default: { post: vi.fn() } }));

import apiClient from '../services/apiClient';

const type = (label, value) => fireEvent.change(screen.getByLabelText(label), { target: { value } });
const click = (name) => fireEvent.click(screen.getByRole('button', { name }));

describe('TwoFactorCard', () => {
  beforeEach(() => vi.clearAllMocks());

  it('sets up two-factor authentication and shows the recovery codes', async () => {
    apiClient.post
      .mockResolvedValueOnce({ data: { secret: 'JBSWY3DP', otpauthUri: 'otpauth://totp/x?secret=JBSWY3DP' } })
      .mockResolvedValueOnce({ data: { recoveryCodes: ['AAAA-BBBB'] } });
    render(<TwoFactorCard initiallyEnabled={false} />);

    type('Confirm your password', 'secret');
    click('Set up');
    expect(await screen.findByText('JBSWY3DP')).toBeInTheDocument();
    expect(screen.getByTitle(/qr code/i)).toBeInTheDocument();

    type('6-digit code', '123456');
    click('Enable');
    expect(await screen.findByText('AAAA-BBBB')).toBeInTheDocument();
    expect(apiClient.post).toHaveBeenNthCalledWith(1, '/api/v1/users/me/2fa/setup', { password: 'secret' });
    expect(apiClient.post).toHaveBeenNthCalledWith(2, '/api/v1/users/me/2fa/confirm', { code: '123456' });
    expect(screen.getByRole('button', { name: 'Disable' })).toBeInTheDocument();
  });

  it('shows the error from the server', async () => {
    apiClient.post.mockRejectedValueOnce({ response: { data: { detail: 'Current password is incorrect.' } } });
    render(<TwoFactorCard initiallyEnabled={false} />);

    type('Confirm your password', 'wrong');
    click('Set up');
    expect(await screen.findByText('Current password is incorrect.')).toBeInTheDocument();
  });

  it('disables it with the password and a code', async () => {
    apiClient.post.mockResolvedValueOnce({});
    render(<TwoFactorCard initiallyEnabled />);

    type('Password to disable', 'secret');
    type('Authenticator or recovery code', '654321');
    click('Disable');
    expect(await screen.findByRole('button', { name: 'Set up' })).toBeInTheDocument();
    expect(apiClient.post).toHaveBeenCalledWith('/api/v1/users/me/2fa/disable', { password: 'secret', code: '654321' });
  });
});
