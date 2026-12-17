import React, { useState } from 'react';
import { useAuth } from '../../hooks/useAuth';
import { Shield, Eye, EyeOff, Lock, User as UserIcon, AlertCircle, Loader2 } from 'lucide-react';

export const LoginPage: React.FC = () => {
  const { login } = useAuth();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [validationErrors, setValidationErrors] = useState<{ username?: string; password?: string }>({});
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [isSubmitting, setIsSubmitting] = useState(false);

  const validate = (): boolean => {
    const errors: { username?: string; password?: string } = {};
    if (!username.trim()) {
      errors.username = 'Username or email is required';
    }
    if (!password) {
      errors.password = 'Password is required';
    }
    setValidationErrors(errors);
    return Object.keys(errors).length === 0;
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setErrorMessage(null);

    if (!validate()) {
      return;
    }

    setIsSubmitting(true);
    try {
      await login(username.trim(), password);
    } catch (err) {
      if (err instanceof Error) {
        setErrorMessage(err.message || 'Invalid username or password');
      } else {
        setErrorMessage('Authentication failed. Please verify your credentials.');
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  return (
    <div className="signin-page">
      <div className="brand-panel">
        <div className="brand-lockup">
          <div className="brand-mark">
            <Shield size={36} aria-hidden="true" />
          </div>
          <span className="brand-name">SUPPORT</span>
        </div>
      </div>

      <div className="signin-form-panel">
        <div className="signin-form">
          <h1 className="signin-title">Sign In</h1>

          {errorMessage && (
            <div role="alert" className="notice notice-error">
              <AlertCircle size={18} aria-hidden="true" />
              <span>{errorMessage}</span>
            </div>
          )}

          <form onSubmit={handleSubmit} noValidate>
            <div className="field">
              <label htmlFor="username">Username or Corporate Email</label>
              <div className="field-control">
                <span className="field-icon">
                  <UserIcon size={18} aria-hidden="true" />
                </span>
                <input
                  id="username"
                  type="text"
                  value={username}
                  onChange={(e) => {
                    setUsername(e.target.value);
                    if (validationErrors.username) {
                      setValidationErrors((prev) => ({ ...prev, username: undefined }));
                    }
                  }}
                  disabled={isSubmitting}
                  autoComplete="username"
                  aria-invalid={validationErrors.username ? true : undefined}
                  aria-describedby={validationErrors.username ? 'username-error' : undefined}
                  className={`input field-input${validationErrors.username ? ' input-invalid' : ''}`}
                />
              </div>
              {validationErrors.username && (
                <span id="username-error" className="field-error">{validationErrors.username}</span>
              )}
            </div>

            <div className="field">
              <label htmlFor="password">Password</label>
              <div className="field-control">
                <span className="field-icon">
                  <Lock size={18} aria-hidden="true" />
                </span>
                <input
                  id="password"
                  type={showPassword ? 'text' : 'password'}
                  value={password}
                  onChange={(e) => {
                    setPassword(e.target.value);
                    if (validationErrors.password) {
                      setValidationErrors((prev) => ({ ...prev, password: undefined }));
                    }
                  }}
                  disabled={isSubmitting}
                  autoComplete="current-password"
                  aria-invalid={validationErrors.password ? true : undefined}
                  aria-describedby={validationErrors.password ? 'password-error' : undefined}
                  className={`input field-input${validationErrors.password ? ' input-invalid' : ''}`}
                />
                <button
                  type="button"
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                  onClick={() => setShowPassword(!showPassword)}
                  className="field-toggle"
                >
                  {showPassword ? <EyeOff size={18} aria-hidden="true" /> : <Eye size={18} aria-hidden="true" />}
                </button>
              </div>
              {validationErrors.password && (
                <span id="password-error" className="field-error">{validationErrors.password}</span>
              )}
            </div>

            <button type="submit" disabled={isSubmitting} className="btn btn-primary signin-submit">
              {isSubmitting ? (
                <>
                  <Loader2 size={18} className="spin" aria-hidden="true" />
                  <span>Authenticating...</span>
                </>
              ) : (
                <span>Sign In</span>
              )}
            </button>
          </form>
        </div>
      </div>
    </div>
  );
};

export const Login = LoginPage;

export default LoginPage;

