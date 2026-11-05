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
    <div style={{ maxWidth: 1400, margin: 'var(--space-2000) auto', padding: '0 var(--space-1500)' }}>
      {/* Notifications */}
      {notification && (
        <div className={`notice notice-${notification.type === 'success' ? 'success' : 'error'}`} role="status">
          <span>{notification.message}</span>
          <button onClick={() => setNotification(null)} style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}>
            <X size={18} />
          </button>
        </div>
      )}

      {/* Header bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1500)' }}>
        <div>
          <h1 style={{ fontSize: 'var(--fs-1750)', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: 'var(--space-750)' }}>
            <ShieldAlert color="var(--primary)" size={26} />
            Administrator Console &bull; Governance &amp; Security Engine
          </h1>
          <p style={{ color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-875)' }}>
            Verify cryptographic hash chains, configure zero-hardcoded dynamic parameters, manage SLA schedules, and inspect DLQ.
          </p>
        </div>
        <button
          onClick={loadTabData}
          disabled={loading}
          className="btn btn-secondary"
          style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}
        >
          <RefreshCw size={16} className={loading ? 'spin' : ''} />
          Refresh View
        </button>
      </div>

      {/* Navigation Tabs */}
      <div style={{
        display: 'flex',
        gap: 'var(--space-500)',
        borderBottom: '1px solid var(--border-subtle)',
        marginBottom: 'var(--space-1500)',
        paddingBottom: 'var(--space-500)',
        flexWrap: 'wrap'
      }}>
        <button
          type="button"
          onClick={() => setActiveTab('AUDIT')}
          aria-pressed={activeTab === 'AUDIT'}
          className={`tab-btn${activeTab === 'AUDIT' ? ' is-active' : ''}`}
        >
          <Hash size={16} /> Cryptographic Audit Trail
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('CONFIGS')}
          aria-pressed={activeTab === 'CONFIGS'}
          className={`tab-btn${activeTab === 'CONFIGS' ? ' is-active' : ''}`}
        >
          <Sliders size={16} /> Dynamic Configurations
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('DEPTS')}
          aria-pressed={activeTab === 'DEPTS'}
          className={`tab-btn${activeTab === 'DEPTS' ? ' is-active' : ''}`}
        >
          <Building2 size={16} /> Resolver Departments
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('SLA')}
          aria-pressed={activeTab === 'SLA'}
          className={`tab-btn${activeTab === 'SLA' ? ' is-active' : ''}`}
        >
          <Calendar size={16} /> SLA Policies &amp; Calendars
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('DLQ')}
          aria-pressed={activeTab === 'DLQ'}
          className={`tab-btn${activeTab === 'DLQ' ? ' is-active' : ''}`}
        >
          <AlertTriangle size={16} /> Dead-Letter Queue (DLQ)
        </button>
      </div>

      {/* TAB 1: Cryptographic Audit Trail */}
      {activeTab === 'AUDIT' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1500)' }}>
          {/* Hero Verification Panel */}
          <div className="card" style={{
            padding: 'var(--space-2000)',
            background: 'var(--bg-card)',
            border: '1px solid var(--border-subtle)',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            flexWrap: 'wrap',
            gap: 'var(--space-1500)'
          }}>
            <div style={{ maxWidth: 700 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-600)', marginBottom: 'var(--space-500)' }}>
                <span className="badge badge-info">SHA-256 Merkle-Style Chaining</span>
                <span style={{ fontSize: 'var(--fs-812)', color: 'var(--text-muted)' }}>Genesis: 0000...0000 (64 zeroes)</span>
              </div>
              <h2 style={{ fontSize: 'var(--fs-1500)', fontWeight: 700, margin: '0 0 var(--space-500) 0', color: 'var(--text-primary)' }}>
                Cryptographic Tamper-Evidence Verification
              </h2>
              <p style={{ color: 'var(--text-secondary)', fontSize: 'var(--fs-875)', margin: 0, lineHeight: 1.6 }}>
                Every compliance action, triage override, and config change generates an immutable hash chain entry:
                <code style={{ background: 'var(--bg-primary)', padding: 'var(--space-200) var(--space-400)', borderRadius: 'var(--radius-sm)', marginLeft: 'var(--space-350)', color: 'var(--primary)', border: '1px solid var(--border-subtle)' }}>
                  H(n) = SHA-256(H(n-1) + Entity + Action + Actor + Timestamp + Details)
                </code>
              </p>
            </div>

            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 'var(--space-750)' }}>
              <button
                onClick={handleVerifyChain}
                disabled={verifyingAudit}
                className="btn btn-primary"
                style={{
                  padding: 'var(--space-850) var(--space-1750)',
                  fontSize: 'var(--fs-1000)',
                  fontWeight: 700,
                  display: 'flex',
                  alignItems: 'center',
                  gap: 'var(--space-600)'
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
              padding: 'var(--space-1250) var(--space-1750)',
              background: auditResult.isChainValid ? 'var(--success-bg)' : 'var(--danger-bg)',
              border: `1px solid ${auditResult.isChainValid ? 'var(--success-border)' : 'var(--danger-border)'}`,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 'var(--space-1000)'
            }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-1000)' }}>
                {auditResult.isChainValid ? (
                  <ShieldCheck size={36} color="var(--primary)" />
                ) : (
                  <ShieldX size={36} color="var(--danger-strong)" />
                )}
                <div>
                  <div style={{ fontSize: 'var(--fs-1100)', fontWeight: 700, color: auditResult.isChainValid ? 'var(--success-text)' : 'var(--danger-text)' }}>
                    {auditResult.isChainValid ? 'HASH CHAIN CRYPTOGRAPHICALLY VALID' : 'HASH CHAIN CORRUPTED / TAMPERED'}
                  </div>
                  <div style={{ fontSize: 'var(--fs-850)', color: 'var(--text-secondary)' }}>
                    {auditResult.message} &bull; <b>{auditResult.verifiedEntries}</b> entries verified sequentially with zero discrepancy.
                  </div>
                </div>
              </div>
            </div>
          )}

          {/* Audit Logs Table */}
          <div className="card" style={{ padding: 'var(--space-1500)' }}>
            <h3 style={{ fontSize: 'var(--fs-1100)', fontWeight: 700, margin: '0 0 var(--space-1000) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <Layers size={18} color="var(--primary)" /> Immutable Audit Trail Records ({auditLogs.length})
            </h3>
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--fs-812)' }}>
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th style={{ padding: 'var(--space-750)' }}>Seq ID</th>
                    <th style={{ padding: 'var(--space-750)' }}>Timestamp</th>
                    <th style={{ padding: 'var(--space-750)' }}>Action</th>
                    <th style={{ padding: 'var(--space-750)' }}>Entity</th>
                    <th style={{ padding: 'var(--space-750)' }}>Actor</th>
                    <th style={{ padding: 'var(--space-750)' }}>SHA-256 Current Hash</th>
                    <th style={{ padding: 'var(--space-750)' }}>Previous Hash</th>
                  </tr>
                </thead>
                <tbody>
                  {auditLogs.map((log) => (
                    <tr key={log.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                      <td style={{ padding: 'var(--space-750)', fontWeight: 700, color: 'var(--primary)' }}>#{log.id}</td>
                      <td style={{ padding: 'var(--space-750)', color: 'var(--text-secondary)' }}>{new Date(log.createdAt).toLocaleString()}</td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        <span className="badge badge-secondary">{log.action}</span>
                      </td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        <span style={{ fontWeight: 600 }}>{log.entityType}</span> ({log.entityId})
                      </td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        <div>{log.actorId}</div>
                        <div style={{ fontSize: 'var(--fs-700)', color: 'var(--text-muted)' }}>{log.actorRole}</div>
                      </td>
                      <td style={{ padding: 'var(--space-750)', fontFamily: 'monospace', color: 'var(--text-primary)' }}>
                        {log.currentHash.substring(0, 12)}...{log.currentHash.substring(log.currentHash.length - 8)}
                      </td>
                      <td style={{ padding: 'var(--space-750)', fontFamily: 'monospace', color: 'var(--text-muted)' }}>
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
        <div className="card" style={{ padding: 'var(--space-1500)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1250)' }}>
            <div>
              <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0 }}>System Runtime Configurations</h2>
              <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0' }}>
                All business rules, confidence thresholds, and system flags are runtime mutable with Redis cache eviction.
              </p>
            </div>
          </div>

          <div style={{ overflowX: 'auto' }}>
            <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--fs-850)' }}>
              <thead>
                <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                  <th style={{ padding: 'var(--space-750)' }}>Key</th>
                  <th style={{ padding: 'var(--space-750)' }}>Value</th>
                  <th style={{ padding: 'var(--space-750)' }}>Type</th>
                  <th style={{ padding: 'var(--space-750)' }}>Description</th>
                  <th style={{ padding: 'var(--space-750)' }}>Last Modified</th>
                  <th style={{ padding: 'var(--space-750)' }}>Action</th>
                </tr>
              </thead>
              <tbody>
                {configs.map(cfg => (
                  <tr key={cfg.configKey} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                    <td style={{ padding: 'var(--space-750)', fontWeight: 600, color: 'var(--text-primary)' }}>{cfg.configKey}</td>
                    <td style={{ padding: 'var(--space-750)', fontFamily: 'monospace', color: 'var(--primary)' }}>
                      <span style={{ background: 'var(--bg-accent)', color: 'var(--primary)', padding: 'var(--space-200) var(--space-500)', borderRadius: 'var(--radius-sm)', border: '1px solid var(--success-border)' }}>
                        {cfg.configValue}
                      </span>
                    </td>
                    <td style={{ padding: 'var(--space-750)' }}>
                      <span className="badge badge-secondary">{cfg.valueType}</span>
                    </td>
                    <td style={{ padding: 'var(--space-750)', color: 'var(--text-secondary)' }}>{cfg.description}</td>
                    <td style={{ padding: 'var(--space-750)', color: 'var(--text-muted)', fontSize: 'var(--fs-750)' }}>
                      {cfg.updatedBy} ({new Date(cfg.updatedAt).toLocaleDateString()})
                    </td>
                    <td style={{ padding: 'var(--space-750)' }}>
                      <button
                        onClick={() => {
                          setEditingConfig(cfg);
                          setNewConfigValue(cfg.configValue);
                          setConfigChangeReason('');
                        }}
                        className="btn btn-secondary"
                        style={{ fontSize: 'var(--fs-750)', padding: 'var(--space-350) var(--space-650)', display: 'flex', alignItems: 'center', gap: 'var(--space-300)' }}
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
        <div className="card" style={{ padding: 'var(--space-1500)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1250)' }}>
            <div>
              <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0 }}>Registered Resolver Departments</h2>
              <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0' }}>
                Routing destinations available for automated and manual triage.
              </p>
            </div>
            <button
              onClick={() => setIsAddDeptModalOpen(true)}
              className="btn btn-primary"
              style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', fontSize: 'var(--fs-850)' }}
            >
              <Plus size={16} /> Register Department
            </button>
          </div>

          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(280px, 1fr))', gap: 'var(--space-1000)' }}>
            {departments.map(dept => (
              <div
                key={dept.id}
                style={{
                  padding: 'var(--space-1250)',
                  borderRadius: 'var(--radius-md)',
                  background: 'var(--bg-glass)',
                  border: '1px solid var(--border-subtle)',
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 'var(--space-500)'
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <span style={{ fontWeight: 700, color: 'var(--primary)' }}>{dept.code}</span>
                  <span className={`badge ${dept.isActive ? 'badge-success' : 'badge-secondary'}`}>
                    {dept.isActive ? 'ACTIVE' : 'INACTIVE'}
                  </span>
                </div>
                <div style={{ fontWeight: 600, fontSize: 'var(--fs-1000)', color: 'var(--text-primary)' }}>{dept.name}</div>
                <div style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)' }}>{dept.description || 'No description provided'}</div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* TAB 4: SLA Policies & Holidays */}
      {activeTab === 'SLA' && (
        <div className="two-col" style={{ gap: 'var(--space-1500)' }}>
          {/* SLA Policies */}
          <div className="card" style={{ padding: 'var(--space-1500)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-1000) 0' }}>SLA Policies</h2>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)' }}>
              {slaPolicies.map(p => (
                <div
                  key={p.id}
                  style={{
                    padding: 'var(--space-1000)',
                    borderRadius: 'var(--radius-md)',
                    background: 'var(--bg-glass)',
                    border: '1px solid var(--border-subtle)'
                  }}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-350)' }}>
                    <span style={{ fontWeight: 700, fontSize: 'var(--fs-950)' }}>{p.policyName}</span>
                    {p.isDefault && <span className="badge badge-primary">DEFAULT POLICY</span>}
                  </div>
                  <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 0 }}>{p.description}</p>
                </div>
              ))}
            </div>
          </div>

          {/* Calendar Holidays */}
          <div className="card" style={{ padding: 'var(--space-1500)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1000)' }}>
              <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0 }}>Company Holidays</h2>
              <button
                onClick={() => setIsAddHolidayModalOpen(true)}
                className="btn btn-secondary"
                style={{ fontSize: 'var(--fs-800)', display: 'flex', alignItems: 'center', gap: 'var(--space-300)' }}
              >
                <Plus size={14} /> Add Holiday
              </button>
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)', maxHeight: 300, overflowY: 'auto' }}>
              {holidays.length === 0 ? (
                <div style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-850)' }}>No holidays registered.</div>
              ) : (
                holidays.map(h => (
                  <div
                    key={h.id}
                    style={{
                      padding: 'var(--space-750) var(--space-1000)',
                      borderRadius: 'var(--radius-md)',
                      background: 'var(--bg-primary)',
                      border: '1px solid var(--border-subtle)',
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center'
                    }}
                  >
                    <span style={{ fontWeight: 600, fontSize: 'var(--fs-850)' }}>{h.holidayName}</span>
                    <span style={{ fontSize: 'var(--fs-812)', color: 'var(--primary)', fontWeight: 600 }}>{h.holidayDate}</span>
                  </div>
                ))
              )}
            </div>
          </div>
        </div>
      )}

      {/* TAB 5: Dead-Letter Queue (DLQ) */}
      {activeTab === 'DLQ' && (
        <div className="card" style={{ padding: 'var(--space-1500)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 'var(--space-1250)' }}>
            <div>
              <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0 }}>Dead-Letter Queue (Failed Integrations)</h2>
              <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0' }}>
                Resilient exponential backoff buffer for transient failures in Jira, Azure DevOps, and Webhooks.
              </p>
            </div>
          </div>

          {dlqItems.length === 0 ? (
            <div style={{ textAlign: 'center', padding: 'var(--space-3000) var(--space-1000)', color: 'var(--text-muted)' }}>
              <CheckCircle2 size={36} color="var(--success)" style={{ marginBottom: 'var(--space-750)', opacity: 0.8 }} />
              <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>DLQ is Clean!</div>
              <p style={{ fontSize: 'var(--fs-812)' }}>No external integration failures currently awaiting retry.</p>
            </div>
          ) : (
            <div style={{ overflowX: 'auto' }}>
              <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 'var(--fs-850)' }}>
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th style={{ padding: 'var(--space-750)' }}>Ticket</th>
                    <th style={{ padding: 'var(--space-750)' }}>System</th>
                    <th style={{ padding: 'var(--space-750)' }}>Operation</th>
                    <th style={{ padding: 'var(--space-750)' }}>Attempts</th>
                    <th style={{ padding: 'var(--space-750)' }}>Error Reason</th>
                    <th style={{ padding: 'var(--space-750)' }}>Status</th>
                    <th style={{ padding: 'var(--space-750)' }}>Action</th>
                  </tr>
                </thead>
                <tbody>
                  {dlqItems.map(item => (
                    <tr key={item.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                      <td style={{ padding: 'var(--space-750)', fontWeight: 700, color: 'var(--primary)' }}>{item.ticketNumber}</td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        <span className="badge badge-info">{item.systemType}</span>
                      </td>
                      <td style={{ padding: 'var(--space-750)' }}>{item.operation}</td>
                      <td style={{ padding: 'var(--space-750)' }}>{item.attemptCount} / {item.maxRetries}</td>
                      <td style={{ padding: 'var(--space-750)', color: 'var(--danger-text)', maxWidth: 300, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {item.errorMessage}
                      </td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        <span className={`badge ${item.isResolved ? 'badge-success' : 'badge-danger'}`}>
                          {item.isResolved ? 'RESOLVED' : 'PENDING'}
                        </span>
                      </td>
                      <td style={{ padding: 'var(--space-750)' }}>
                        {!item.isResolved && (
                          <button
                            onClick={() => handleRetryDlq(item.id)}
                            disabled={retryingDlqId === item.id}
                            className="btn btn-secondary"
                            style={{ fontSize: 'var(--fs-750)', padding: 'var(--space-350) var(--space-650)', display: 'flex', alignItems: 'center', gap: 'var(--space-300)' }}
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
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 520, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <Edit2 size={18} color="var(--primary)" />
              Update Parameter: {editingConfig.configKey}
            </h2>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Updates apply instantly, invalidate Redis cache, and append to the cryptographic audit trail.
            </p>

            <form onSubmit={handleSaveConfig} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="adminconsole-field-1" className="form-label">Configuration Value ({editingConfig.valueType}) *</label>
                <input id="adminconsole-field-1"
                  type="text"
                  className="input"
                  value={newConfigValue}
                  onChange={(e) => setNewConfigValue(e.target.value)}
                  required
                />
              </div>

              <div>
                <label htmlFor="adminconsole-field-2" className="form-label">Mandatory Change Justification *</label>
                <textarea id="adminconsole-field-2"
                  className="input"
                  rows={3}
                  placeholder="Reason for modifying parameter..."
                  value={configChangeReason}
                  onChange={(e) => setConfigChangeReason(e.target.value)}
                  required
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)' }}>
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
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 480, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <Building2 size={20} color="var(--primary)" /> Register Resolver Department
            </h2>
            <form onSubmit={handleCreateDept} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)', marginTop: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="adminconsole-field-3" className="form-label">Department Code *</label>
                <input id="adminconsole-field-3"
                  type="text"
                  className="input"
                  placeholder="e.g. SRE"
                  value={newDeptCode}
                  onChange={(e) => setNewDeptCode(e.target.value.toUpperCase())}
                  required
                />
              </div>
              <div>
                <label htmlFor="adminconsole-field-4" className="form-label">Department Name *</label>
                <input id="adminconsole-field-4"
                  type="text"
                  className="input"
                  placeholder="e.g. Site Reliability Engineering"
                  value={newDeptName}
                  onChange={(e) => setNewDeptName(e.target.value)}
                  required
                />
              </div>
              <div>
                <label htmlFor="adminconsole-field-5" className="form-label">Description</label>
                <textarea id="adminconsole-field-5"
                  className="input"
                  rows={2}
                  placeholder="Responsibilities..."
                  value={newDeptDesc}
                  onChange={(e) => setNewDeptDesc(e.target.value)}
                />
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)' }}>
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
        <div className="modal-overlay">
          <div className="card" style={{ width: '100%', maxWidth: 450, padding: 'var(--space-1750)' }}>
            <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-500) 0', display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
              <Calendar size={20} color="var(--primary)" /> Add Company Holiday
            </h2>
            <form onSubmit={handleAddHoliday} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)', marginTop: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="adminconsole-field-6" className="form-label">Holiday Date (YYYY-MM-DD) *</label>
                <input id="adminconsole-field-6"
                  type="date"
                  className="input"
                  value={holidayDate}
                  onChange={(e) => setHolidayDate(e.target.value)}
                  required
                />
              </div>
              <div>
                <label htmlFor="adminconsole-field-7" className="form-label">Holiday Name *</label>
                <input id="adminconsole-field-7"
                  type="text"
                  className="input"
                  placeholder="e.g. New Year's Day"
                  value={holidayName}
                  onChange={(e) => setHolidayName(e.target.value)}
                  required
                />
              </div>
              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)' }}>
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



