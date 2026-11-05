import React, { useState, useEffect, useCallback } from 'react';
import type {
  AuditLog,
  AuditVerificationResult,
  SystemConfig,
  Department,
  SlaPolicy,
  CalendarHoliday,
  FailedIntegration
} from '../types';
import { api } from '../services/api';
import {
  ShieldAlert,
  ShieldCheck,
  ShieldX,
  Sliders,
  Building2,
  Calendar,
  AlertTriangle,
  RefreshCw,
  CheckCircle2,
  RotateCcw,
  Edit2,
  Plus,
  Hash,
  X,
  Layers
} from 'lucide-react';

export const AdminConsole: React.FC = () => {
  const [activeTab, setActiveTab] = useState<'AUDIT' | 'CONFIGS' | 'DEPTS' | 'SLA' | 'DLQ'>('AUDIT');
  const [loading, setLoading] = useState(false);
  const [notification, setNotification] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Audit Chain State
  const [auditLogs, setAuditLogs] = useState<AuditLog[]>([]);
  const [auditResult, setAuditResult] = useState<AuditVerificationResult | null>(null);
  const [verifyingAudit, setVerifyingAudit] = useState(false);

  // Configs State
  const [configs, setConfigs] = useState<SystemConfig[]>([]);
  const [editingConfig, setEditingConfig] = useState<SystemConfig | null>(null);
  const [newConfigValue, setNewConfigValue] = useState('');
  const [configChangeReason, setConfigChangeReason] = useState('');

  // Departments State
  const [departments, setDepartments] = useState<Department[]>([]);
  const [isAddDeptModalOpen, setIsAddDeptModalOpen] = useState(false);
  const [newDeptCode, setNewDeptCode] = useState('');
  const [newDeptName, setNewDeptName] = useState('');
  const [newDeptDesc, setNewDeptDesc] = useState('');

  // SLA & Calendar State
  const [slaPolicies, setSlaPolicies] = useState<SlaPolicy[]>([]);
  const [holidays, setHolidays] = useState<CalendarHoliday[]>([]);
  const [isAddHolidayModalOpen, setIsAddHolidayModalOpen] = useState(false);
  const [holidayDate, setHolidayDate] = useState('');
  const [holidayName, setHolidayName] = useState('');

  // DLQ State
  const [dlqItems, setDlqItems] = useState<FailedIntegration[]>([]);
  const [retryingDlqId, setRetryingDlqId] = useState<number | null>(null);

  const loadTabData = useCallback(async () => {
    setLoading(true);
    try {
      if (activeTab === 'AUDIT') {
        const res = await api.getAuditLogs(0, 50);
        setAuditLogs(res.content || []);
      } else if (activeTab === 'CONFIGS') {
        const res = await api.getConfigs();
        setConfigs(res || []);
      } else if (activeTab === 'DEPTS') {
        const res = await api.getDepartments();
        setDepartments(res || []);
      } else if (activeTab === 'SLA') {
        const [policies, hols] = await Promise.all([
          api.getSlaPolicies().catch(() => [] as SlaPolicy[]),
          api.getCalendarHolidays(1).catch(() => [] as CalendarHoliday[])
        ]);
        setSlaPolicies(policies);
        setHolidays(hols);
      } else if (activeTab === 'DLQ') {
        const res = await api.getFailedIntegrations(0, 50);
        setDlqItems(res.content || []);
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load administration data' });
    } finally {
      setLoading(false);
    }
  }, [activeTab]);

  useEffect(() => {
    let active = true;
    const fetchData = async () => {
      try {
        if (activeTab === 'AUDIT') {
          const res = await api.getAuditLogs(0, 50);
          if (active) setAuditLogs(res.content || []);
        } else if (activeTab === 'CONFIGS') {
          const res = await api.getConfigs();
          if (active) setConfigs(res || []);
        } else if (activeTab === 'DEPTS') {
          const res = await api.getDepartments();
          if (active) setDepartments(res || []);
        } else if (activeTab === 'SLA') {
          const [policies, hols] = await Promise.all([
            api.getSlaPolicies().catch(() => [] as SlaPolicy[]),
            api.getCalendarHolidays(1).catch(() => [] as CalendarHoliday[])
          ]);
          if (active) {
            setSlaPolicies(policies);
            setHolidays(hols);
          }
        } else if (activeTab === 'DLQ') {
          const res = await api.getFailedIntegrations(0, 50);
          if (active) setDlqItems(res.content || []);
        }
      } catch (err: any) {
        if (active) {
          setNotification({ type: 'error', message: err.message || 'Failed to load administration data' });
        }
      } finally {
        if (active) setLoading(false);
      }
    };

    void fetchData();

    return () => {
      active = false;
    };
  }, [activeTab]);

  const handleVerifyChain = async () => {
    setVerifyingAudit(true);
    try {
      const res = await api.verifyAuditChain();
      setAuditResult(res);
      setNotification({
        type: res.isChainValid ? 'success' : 'error',
        message: res.message
      });
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Verification request failed' });
    } finally {
      setVerifyingAudit(false);
    }
  };

  const handleSaveConfig = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!editingConfig || !configChangeReason.trim()) {
      setNotification({ type: 'error', message: 'Change justification reason is mandatory' });
      return;
    }
    setLoading(true);
    try {
      await api.updateConfig(editingConfig.configKey, newConfigValue, configChangeReason);
      setNotification({ type: 'success', message: `Configuration '${editingConfig.configKey}' updated with audit entry!` });
      setEditingConfig(null);
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Config update failed' });
    } finally {
      setLoading(false);
    }
  };

  const handleCreateDept = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newDeptCode.trim() || !newDeptName.trim()) return;
    setLoading(true);
    try {
      await api.createDepartment(newDeptCode.trim(), newDeptName.trim(), newDeptDesc.trim());
      setNotification({ type: 'success', message: `Department '${newDeptName}' created successfully!` });
      setIsAddDeptModalOpen(false);
      setNewDeptCode('');
      setNewDeptName('');
      setNewDeptDesc('');
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Department creation failed' });
    } finally {
      setLoading(false);
    }
  };

  const handleAddHoliday = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!holidayDate || !holidayName.trim()) return;
    setLoading(true);
    try {
      await api.addHoliday(1, holidayDate, holidayName.trim());
      setNotification({ type: 'success', message: `Holiday '${holidayName}' added to calendar!` });
      setIsAddHolidayModalOpen(false);
      setHolidayDate('');
      setHolidayName('');
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to add holiday' });
    } finally {
      setLoading(false);
    }
  };

  const handleRetryDlq = async (id: number) => {
    setRetryingDlqId(id);
    try {
      const res = await api.retryFailedIntegration(id);
      setNotification({
        type: res.isResolved ? 'success' : 'error',
        message: res.isResolved ? 'Integration resolved successfully!' : `Retry attempted. Errors: ${res.errorMessage}`
      });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Retry operation failed' });
    } finally {
      setRetryingDlqId(null);
    }
  };

  return (
    <div style={{ maxWidth: 1400, margin: '2rem auto', padding: '0 1.5rem' }}>
      {/* Notifications */}
      {notification && (
        <div style={{
          padding: '1rem 1.5rem',
          borderRadius: 'var(--radius-md)',
          marginBottom: '1.5rem',
          background: notification.type === 'success' ? 'rgba(16, 185, 129, 0.15)' : 'rgba(244, 63, 94, 0.15)',
          border: `1px solid ${notification.type === 'success' ? 'rgba(16, 185, 129, 0.4)' : 'rgba(244, 63, 94, 0.4)'}`,
          color: notification.type === 'success' ? '#34d399' : '#fb7185',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between'
        }}>
          <span>{notification.message}</span>
          <button onClick={() => setNotification(null)} style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}>
            <X size={18} />
          </button>
        </div>
      )}

      {/* Header bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.5rem' }}>
        <div>
          <h1 style={{ fontSize: '1.75rem', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
            <ShieldAlert color="var(--primary)" size={26} />
            Administrator Console • Governance &amp; Security Engine
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: '0.25rem 0 0 0', fontSize: '0.875rem' }}>
            Verify cryptographic hash chains, configure zero-hardcoded dynamic parameters, manage SLA schedules, and inspect DLQ.
          </p>
        </div>
        <button
          onClick={loadTabData}
          disabled={loading}
          className="btn btn-secondary"
          style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}
        >
          <RefreshCw size={16} className={loading ? 'spin' : ''} />
          Refresh View
        </button>
      </div>

      {/* Navigation Tabs */}
      <div style={{
        display: 'flex',
        gap: '0.5rem',
        borderBottom: '1px solid var(--border-subtle)',
        marginBottom: '1.5rem',
        paddingBottom: '0.5rem',
        flexWrap: 'wrap'
      }}>
        <button
          onClick={() => setActiveTab('AUDIT')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.5rem',
            padding: '0.65rem 1.25rem',
            borderRadius: 'var(--radius-md)',
            border: 'none',
            background: activeTab === 'AUDIT' ? 'var(--primary-gradient)' : 'transparent',
            color: activeTab === 'AUDIT' ? '#fff' : 'var(--text-secondary)',
            cursor: 'pointer',
            fontWeight: 600,
            fontSize: '0.875rem',
            boxShadow: activeTab === 'AUDIT' ? 'var(--shadow-glow)' : 'none'
          }}
        >
          <Hash size={16} /> Cryptographic Audit Trail
        </button>

        <button
          onClick={() => setActiveTab('CONFIGS')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.5rem',
            padding: '0.65rem 1.25rem',
            borderRadius: 'var(--radius-md)',
            border: 'none',
            background: activeTab === 'CONFIGS' ? 'var(--primary-gradient)' : 'transparent',
            color: activeTab === 'CONFIGS' ? '#fff' : 'var(--text-secondary)',
            cursor: 'pointer',
            fontWeight: 600,
            fontSize: '0.875rem',
            boxShadow: activeTab === 'CONFIGS' ? 'var(--shadow-glow)' : 'none'
          }}
        >
          <Sliders size={16} /> Dynamic Configurations
        </button>

        <button
          onClick={() => setActiveTab('DEPTS')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.5rem',
            padding: '0.65rem 1.25rem',
            borderRadius: 'var(--radius-md)',
            border: 'none',
            background: activeTab === 'DEPTS' ? 'var(--primary-gradient)' : 'transparent',
            color: activeTab === 'DEPTS' ? '#fff' : 'var(--text-secondary)',
            cursor: 'pointer',
            fontWeight: 600,
            fontSize: '0.875rem',
            boxShadow: activeTab === 'DEPTS' ? 'var(--shadow-glow)' : 'none'
          }}
        >
          <Building2 size={16} /> Resolver Departments
        </button>

        <button
          onClick={() => setActiveTab('SLA')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.5rem',
            padding: '0.65rem 1.25rem',
            borderRadius: 'var(--radius-md)',
            border: 'none',
            background: activeTab === 'SLA' ? 'var(--primary-gradient)' : 'transparent',
            color: activeTab === 'SLA' ? '#fff' : 'var(--text-secondary)',
            cursor: 'pointer',
            fontWeight: 600,
            fontSize: '0.875rem',
            boxShadow: activeTab === 'SLA' ? 'var(--shadow-glow)' : 'none'
          }}
        >
          <Calendar size={16} /> SLA Policies &amp; Calendars
        </button>

        <button
          onClick={() => setActiveTab('DLQ')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: '0.5rem',
            padding: '0.65rem 1.25rem',
            borderRadius: 'var(--radius-md)',
            border: 'none',
            background: activeTab === 'DLQ' ? 'var(--primary-gradient)' : 'transparent',
            color: activeTab === 'DLQ' ? '#fff' : 'var(--text-secondary)',
            cursor: 'pointer',
            fontWeight: 600,
            fontSize: '0.875rem',
            boxShadow: activeTab === 'DLQ' ? 'var(--shadow-glow)' : 'none'
          }}
        >
          <AlertTriangle size={16} /> Dead-Letter Queue (DLQ)
        </button>
      </div>

      {/* TAB 1: Cryptographic Audit Trail */}
      {activeTab === 'AUDIT' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: '1.5rem' }}>
          {/* Hero Verification Panel */}
          <div className="card" style={{
            padding: '2rem',
            background: 'linear-gradient(135deg, rgba(30, 41, 59, 0.9) 0%, rgba(15, 23, 42, 0.95) 100%)',
            border: '1px solid rgba(99, 102, 241, 0.3)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            flexWrap: 'wrap',
            gap: '1.5rem'
          }}>
            <div style={{ maxWidth: 700 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '0.6rem', marginBottom: '0.5rem' }}>
                <span className="badge badge-primary">SHA-256 Merkle-Style Chaining</span>
                <span style={{ fontSize: '0.8125rem', color: 'var(--text-muted)' }}>Genesis: 0000...0000 (64 zeroes)</span>
              </div>
              <h2 style={{ fontSize: '1.5rem', fontWeight: 700, margin: '0 0 0.5rem 0' }}>
                Cryptographic Tamper-Evidence Verification
              </h2>
              <p style={{ color: 'var(--text-secondary)', fontSize: '0.875rem', margin: 0, lineHeight: 1.6 }}>
                Every compliance action, triage override, and config change generates an immutable hash chain entry:
                <code style={{ background: 'rgba(0,0,0,0.4)', padding: '0.2rem 0.4rem', borderRadius: 4, marginLeft: '0.35rem', color: '#818cf8' }}>
                  H(n) = SHA-256(H(n-1) + Entity + Action + Actor + Timestamp + Details)
                </code>
              </p>
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: '0.75rem' }}>
              <button
                onClick={handleVerifyChain}
                disabled={verifyingAudit}
                className="btn btn-primary"
                style={{
                  padding: '0.85rem 1.75rem',
                  fontSize: '1rem',
                  fontWeight: 700,
                  display: 'flex',
                  alignItems: 'center',
                  gap: '0.6rem',
                  boxShadow: 'var(--shadow-glow)'
                }}
              >
                <ShieldCheck size={20} />
                {verifyingAudit ? 'Verifying Integrity...' : 'Verify SHA-256 Hash Chain'}
              </button>
            </div>
          </div>

          {/* Verification Result Banner if available */}
          {auditResult && (
            <div className="card" style={{
              padding: '1.25rem 1.75rem',
              background: auditResult.isChainValid ? 'rgba(16, 185, 129, 0.12)' : 'rgba(244, 63, 94, 0.15)',
              border: `1px solid ${auditResult.isChainValid ? 'rgba(16, 185, 129, 0.4)' : 'rgba(244, 63, 94, 0.4)'}`,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: '1rem'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: '1rem' }}>
                {auditResult.isChainValid ? (
                  <ShieldCheck size={36} color="#10b981" />
                ) : (
                  <ShieldX size={36} color="#f43f5e" />
                )}
                <div>
                  <div style={{ fontSize: '1.1rem', fontWeight: 700, color: auditResult.isChainValid ? '#34d399' : '#fb7185' }}>
                    {auditResult.isChainValid ? 'HASH CHAIN CRYPTOGRAPHICALLY VALID' : 'HASH CHAIN CORRUPTED / TAMPERED'}
                  </div>
                  <div style={{ fontSize: '0.85rem', color: 'var(--text-secondary)' }}>
                    {auditResult.message} • <b>{auditResult.verifiedEntries}</b> entries verified sequentially with zero discrepancy.
                  </div>
                </div>
              </div>
            </div>
          )}

          {/* Audit Logs Table */}
          <div className="card" style={{ padding: '1.5rem' }}>
            <h3 style={{ fontSize: '1.1rem', fontWeight: 700, margin: '0 0 1rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <Layers size={18} color="var(--primary)" /> Immutable Audit Trail Records ({auditLogs.length})
            </h3>
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.8125rem' }}>
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th style={{ padding: '0.75rem' }}>Seq ID</th>
                    <th style={{ padding: '0.75rem' }}>Timestamp</th>
                    <th style={{ padding: '0.75rem' }}>Action</th>
                    <th style={{ padding: '0.75rem' }}>Entity</th>
                    <th style={{ padding: '0.75rem' }}>Actor</th>
                    <th style={{ padding: '0.75rem' }}>SHA-256 Current Hash</th>
                    <th style={{ padding: '0.75rem' }}>Previous Hash</th>
                  </tr>
                </thead>
                <tbody>
                  {auditLogs.map((log) => (
                    <tr key={log.id} style={{ borderBottom: '1px solid rgba(255,255,255,0.04)' }}>
                      <td style={{ padding: '0.75rem', fontWeight: 700, color: 'var(--primary)' }}>#{log.id}</td>
                      <td style={{ padding: '0.75rem', color: 'var(--text-secondary)' }}>{new Date(log.createdAt).toLocaleString()}</td>
                      <td style={{ padding: '0.75rem' }}>
                        <span className="badge badge-secondary">{log.action}</span>
                      </td>
                      <td style={{ padding: '0.75rem' }}>
                        <span style={{ fontWeight: 600 }}>{log.entityType}</span> ({log.entityId})
                      </td>
                      <td style={{ padding: '0.75rem' }}>
                        <div>{log.actorId}</div>
                        <div style={{ fontSize: '0.7rem', color: 'var(--text-muted)' }}>{log.actorRole}</div>
                      </td>
                      <td style={{ padding: '0.75rem', fontFamily: 'monospace', color: '#a5b4fc' }}>
                        {log.currentHash.substring(0, 12)}...{log.currentHash.substring(log.currentHash.length - 8)}
                      </td>
                      <td style={{ padding: '0.75rem', fontFamily: 'monospace', color: 'var(--text-muted)' }}>
                        {log.previousHash.substring(0, 8)}...
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {/* TAB 2: Dynamic Configurations */}
      {activeTab === 'CONFIGS' && (
        <div className="card" style={{ padding: '1.5rem' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.25rem' }}>
            <div>
              <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: 0 }}>System Runtime Configurations</h2>
              <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', margin: '0.25rem 0 0 0' }}>
                All business rules, confidence thresholds, and system flags are runtime mutable with Redis cache eviction.
              </p>
            </div>
          </div>

          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.85rem' }}>
              <thead>
                <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                  <th style={{ padding: '0.75rem' }}>Key</th>
                  <th style={{ padding: '0.75rem' }}>Value</th>
                  <th style={{ padding: '0.75rem' }}>Type</th>
                  <th style={{ padding: '0.75rem' }}>Description</th>
                  <th style={{ padding: '0.75rem' }}>Last Modified</th>
                  <th style={{ padding: '0.75rem' }}>Action</th>
                </tr>
              </thead>
              <tbody>
                {configs.map(cfg => (
                  <tr key={cfg.configKey} style={{ borderBottom: '1px solid rgba(255,255,255,0.04)' }}>
                    <td style={{ padding: '0.75rem', fontWeight: 600, color: 'var(--text-primary)' }}>{cfg.configKey}</td>
                    <td style={{ padding: '0.75rem', fontFamily: 'monospace', color: 'var(--primary)' }}>
                      <span style={{ background: 'rgba(99, 102, 241, 0.1)', padding: '0.2rem 0.5rem', borderRadius: 4 }}>
                        {cfg.configValue}
                      </span>
                    </td>
                    <td style={{ padding: '0.75rem' }}>
                      <span className="badge badge-secondary">{cfg.valueType}</span>
                    </td>
                    <td style={{ padding: '0.75rem', color: 'var(--text-secondary)' }}>{cfg.description}</td>
                    <td style={{ padding: '0.75rem', color: 'var(--text-muted)', fontSize: '0.75rem' }}>
                      {cfg.updatedBy} ({new Date(cfg.updatedAt).toLocaleDateString()})
                    </td>
                    <td style={{ padding: '0.75rem' }}>
                      <button
                        onClick={() => {
                          setEditingConfig(cfg);
                          setNewConfigValue(cfg.configValue);
                          setConfigChangeReason('');
                        }}
                        className="btn btn-secondary"
                        style={{ fontSize: '0.75rem', padding: '0.35rem 0.65rem', display: 'flex', alignItems: 'center', gap: '0.3rem' }}
                      >
                        <Edit2 size={12} /> Edit
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* TAB 3: Resolver Departments */}
      {activeTab === 'DEPTS' && (
        <div className="card" style={{ padding: '1.5rem' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.25rem' }}>
            <div>
              <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: 0 }}>Registered Resolver Departments</h2>
              <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', margin: '0.25rem 0 0 0' }}>
                Routing destinations available for automated and manual triage.
              </p>
            </div>
            <button
              onClick={() => setIsAddDeptModalOpen(true)}
              className="btn btn-primary"
              style={{ display: 'flex', alignItems: 'center', gap: '0.4rem', fontSize: '0.85rem' }}
            >
              <Plus size={16} /> Register Department
            </button>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(280px, 1fr))', gap: '1rem' }}>
            {departments.map(dept => (
              <div
                key={dept.id}
                style={{
                  padding: '1.25rem',
                  borderRadius: 'var(--radius-md)',
                  background: 'var(--bg-glass)',
                  border: '1px solid var(--border-subtle)',
                  display: 'flex',
                  flexDirection: 'column',
                  gap: '0.5rem'
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <span style={{ fontWeight: 700, color: 'var(--primary)' }}>{dept.code}</span>
                  <span className={`badge ${dept.isActive ? 'badge-success' : 'badge-secondary'}`}>
                    {dept.isActive ? 'ACTIVE' : 'INACTIVE'}
                  </span>
                </div>
                <div style={{ fontWeight: 600, fontSize: '1rem', color: 'var(--text-primary)' }}>{dept.name}</div>
                <div style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)' }}>{dept.description || 'No description provided'}</div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* TAB 4: SLA Policies & Holidays */}
      {activeTab === 'SLA' && (
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '1.5rem' }}>
          {/* SLA Policies */}
          <div className="card" style={{ padding: '1.5rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 1rem 0' }}>SLA Policies</h2>
            <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
              {slaPolicies.map(p => (
                <div
                  key={p.id}
                  style={{
                    padding: '1rem',
                    borderRadius: 'var(--radius-md)',
                    background: 'var(--bg-glass)',
                    border: '1px solid var(--border-subtle)'
                  }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '0.35rem' }}>
                    <span style={{ fontWeight: 700, fontSize: '0.95rem' }}>{p.policyName}</span>
                    {p.isDefault && <span className="badge badge-primary">DEFAULT POLICY</span>}
                  </div>
                  <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', margin: 0 }}>{p.description}</p>
                </div>
              ))}
            </div>
          </div>

          {/* Calendar Holidays */}
          <div className="card" style={{ padding: '1.5rem' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem' }}>
              <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: 0 }}>Company Holidays</h2>
              <button
                onClick={() => setIsAddHolidayModalOpen(true)}
                className="btn btn-secondary"
                style={{ fontSize: '0.8rem', display: 'flex', alignItems: 'center', gap: '0.3rem' }}
              >
                <Plus size={14} /> Add Holiday
              </button>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem', maxHeight: 300, overflowY: 'auto' }}>
              {holidays.length === 0 ? (
                <div style={{ color: 'var(--text-muted)', fontSize: '0.85rem' }}>No holidays registered.</div>
              ) : (
                holidays.map(h => (
                  <div
                    key={h.id}
                    style={{
                      padding: '0.75rem 1rem',
                      borderRadius: 'var(--radius-md)',
                      background: 'rgba(255,255,255,0.03)',
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center'
                    }}
                  >
                    <span style={{ fontWeight: 600, fontSize: '0.85rem' }}>{h.holidayName}</span>
                    <span style={{ fontSize: '0.8125rem', color: 'var(--primary)' }}>{h.holidayDate}</span>
                  </div>
                ))
              )}
            </div>
          </div>
        </div>
      )}

      {/* TAB 5: Dead-Letter Queue (DLQ) */}
      {activeTab === 'DLQ' && (
        <div className="card" style={{ padding: '1.5rem' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1.25rem' }}>
            <div>
              <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: 0 }}>Dead-Letter Queue (Failed Integrations)</h2>
              <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', margin: '0.25rem 0 0 0' }}>
                Resilient exponential backoff buffer for transient failures in Jira, Azure DevOps, and Webhooks.
              </p>
            </div>
          </div>

          {dlqItems.length === 0 ? (
            <div style={{ textAlign: 'center', padding: '3rem 1rem', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: '0.75rem', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>DLQ is Clean!</div>
              <p style={{ fontSize: '0.8125rem' }}>No external integration failures currently awaiting retry.</p>
            </div>
          ) : (
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: '0.85rem' }}>
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th style={{ padding: '0.75rem' }}>Ticket</th>
                    <th style={{ padding: '0.75rem' }}>System</th>
                    <th style={{ padding: '0.75rem' }}>Operation</th>
                    <th style={{ padding: '0.75rem' }}>Attempts</th>
                    <th style={{ padding: '0.75rem' }}>Error Reason</th>
                    <th style={{ padding: '0.75rem' }}>Status</th>
                    <th style={{ padding: '0.75rem' }}>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {dlqItems.map(item => (
                    <tr key={item.id} style={{ borderBottom: '1px solid rgba(255,255,255,0.04)' }}>
                      <td style={{ padding: '0.75rem', fontWeight: 700, color: 'var(--primary)' }}>{item.ticketNumber}</td>
                      <td style={{ padding: '0.75rem' }}>
                        <span className="badge badge-info">{item.systemType}</span>
                      </td>
                      <td style={{ padding: '0.75rem' }}>{item.operation}</td>
                      <td style={{ padding: '0.75rem' }}>{item.attemptCount} / {item.maxRetries}</td>
                      <td style={{ padding: '0.75rem', color: '#fb7185', maxWidth: 300, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {item.errorMessage}
                      </td>
                      <td style={{ padding: '0.75rem' }}>
                        <span className={`badge ${item.isResolved ? 'badge-success' : 'badge-danger'}`}>
                          {item.isResolved ? 'RESOLVED' : 'PENDING'}
                        </span>
                      </td>
                      <td style={{ padding: '0.75rem' }}>
                        {!item.isResolved && (
                          <button
                            onClick={() => handleRetryDlq(item.id)}
                            disabled={retryingDlqId === item.id}
                            className="btn btn-secondary"
                            style={{ fontSize: '0.75rem', padding: '0.35rem 0.65rem', display: 'flex', alignItems: 'center', gap: '0.3rem' }}
                          >
                            <RotateCcw size={12} className={retryingDlqId === item.id ? 'spin' : ''} />
                            Retry Now
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}

      {/* Edit Config Modal */}
      {editingConfig && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 520, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <Edit2 size={18} color="var(--primary)" />
              Update Parameter: {editingConfig.configKey}
            </h2>
            <p style={{ fontSize: '0.8125rem', color: 'var(--text-secondary)', marginBottom: '1.25rem' }}>
              Updates apply instantly, invalidate Redis cache, and append to the cryptographic audit trail.
            </p>

            <form onSubmit={handleSaveConfig} style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
              <div>
                <label className="form-label">Configuration Value ({editingConfig.valueType}) *</label>
                <input
                  type="text"
                  className="input"
                  value={newConfigValue}
                  onChange={(e) => setNewConfigValue(e.target.value)}
                  required
                />
              </div>

              <div>
                <label className="form-label">Mandatory Change Justification *</label>
                <textarea
                  className="input"
                  rows={3}
                  placeholder="Reason for modifying parameter..."
                  value={configChangeReason}
                  onChange={(e) => setConfigChangeReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem', marginTop: '0.5rem' }}>
                <button
                  type="button"
                  onClick={() => setEditingConfig(null)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={loading}
                  className="btn btn-primary"
                >
                  Save &amp; Audit
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Add Department Modal */}
      {isAddDeptModalOpen && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <Building2 size={20} color="var(--primary)" /> Register Resolver Department
            </h2>
            <form onSubmit={handleCreateDept} style={{ display: 'flex', flexDirection: 'column', gap: '1rem', marginTop: '1rem' }}>
              <div>
                <label className="form-label">Department Code *</label>
                <input
                  type="text"
                  className="input"
                  placeholder="e.g. SRE"
                  value={newDeptCode}
                  onChange={(e) => setNewDeptCode(e.target.value.toUpperCase())}
                  required
                />
              </div>
              <div>
                <label className="form-label">Department Name *</label>
                <input
                  type="text"
                  className="input"
                  placeholder="e.g. Site Reliability Engineering"
                  value={newDeptName}
                  onChange={(e) => setNewDeptName(e.target.value)}
                  required
                />
              </div>
              <div>
                <label className="form-label">Description</label>
                <textarea
                  className="input"
                  rows={2}
                  placeholder="Responsibilities..."
                  value={newDeptDesc}
                  onChange={(e) => setNewDeptDesc(e.target.value)}
                />
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem' }}>
                <button
                  type="button"
                  onClick={() => setIsAddDeptModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={loading}
                  className="btn btn-primary"
                >
                  Create Department
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Add Holiday Modal */}
      {isAddHolidayModalOpen && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          right: 0,
          bottom: 0,
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="card" style={{ width: '100%', maxWidth: 450, padding: '1.75rem' }}>
            <h2 style={{ fontSize: '1.25rem', fontWeight: 700, margin: '0 0 0.5rem 0', display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
              <Calendar size={20} color="var(--primary)" /> Add Company Holiday
            </h2>
            <form onSubmit={handleAddHoliday} style={{ display: 'flex', flexDirection: 'column', gap: '1rem', marginTop: '1rem' }}>
              <div>
                <label className="form-label">Holiday Date (YYYY-MM-DD) *</label>
                <input
                  type="date"
                  className="input"
                  value={holidayDate}
                  onChange={(e) => setHolidayDate(e.target.value)}
                  required
                />
              </div>
              <div>
                <label className="form-label">Holiday Name *</label>
                <input
                  type="text"
                  className="input"
                  placeholder="e.g. New Year's Day"
                  value={holidayName}
                  onChange={(e) => setHolidayName(e.target.value)}
                  required
                />
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: '0.75rem' }}>
                <button
                  type="button"
                  onClick={() => setIsAddHolidayModalOpen(false)}
                  className="btn btn-secondary"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={loading}
                  className="btn btn-primary"
                >
                  Add Holiday
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
};
