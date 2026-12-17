import React, { useState, useEffect, useCallback, useRef } from 'react';
import { ApiError, api } from '../../services/api';
import type { TicketDetail, TicketSummary, TicketType } from '../../types';
import { TicketHistoryView } from '../../components/ticket/TicketHistoryView';
import { TicketAttachmentsView } from '../../components/ticket/TicketAttachmentsView';
import { ModalDialog } from '../../components/common/ModalDialog';
import {
  AlertCircle,
  CheckCircle2,
  FileText,
  MessageSquare,
  Plus,
  RefreshCw,
  Search,
  Send,
  UploadCloud,
  X,
} from 'lucide-react';

export const RequesterPortal: React.FC = () => {
  const [activeTab, setActiveTab] = useState<'SUBMIT' | 'MY_TICKETS'>('SUBMIT');
  const [tickets, setTickets] = useState<TicketSummary[]>([]);
  const [selectedTicket, setSelectedTicket] = useState<TicketDetail | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const [searchKeyword, setSearchKeyword] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const [priorityFilter, setPriorityFilter] = useState('');

  // Form State
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [submissionType, setSubmissionType] = useState<TicketType>('BUG');
  const [affectedArea, setAffectedArea] = useState('');
  const [affectedService, setAffectedService] = useState('');
  const [attachments, setAttachments] = useState<File[]>([]);
  const [attachmentPreviews, setAttachmentPreviews] = useState<string[]>([]);
  const [submissionSuccess, setSubmissionSuccess] = useState<string | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [detailError, setDetailError] = useState<string | null>(null);
  const [pendingTransition, setPendingTransition] = useState<'CANCELLED' | 'REOPENED' | null>(null);
  const [transitionReason, setTransitionReason] = useState('');
  const [isClosingTicket, setIsClosingTicket] = useState(false);
  const previewUrlsRef = useRef<string[]>([]);
  const addMoreFileInputRef = useRef<HTMLInputElement>(null);

  // Comments State
  const [commentText, setCommentText] = useState('');

  useEffect(() => {
    previewUrlsRef.current = attachmentPreviews;
  }, [attachmentPreviews]);

  useEffect(() => {
    return () => {
      previewUrlsRef.current.forEach((url) => URL.revokeObjectURL(url));
    };
  }, []);

  const loadMyTickets = useCallback(async () => {
    setIsLoading(true);
    try {
      const res = await api.getMyTickets({
        status: statusFilter || undefined,
        priority: priorityFilter || undefined,
        keyword: searchKeyword.trim() || undefined,
        page: 0,
        size: 50,
      });
      setTickets(res.content || []);
    } catch (err: any) {
      setErrorMessage(err.message || 'Failed to load tickets');
    } finally {
      setIsLoading(false);
    }
  }, [searchKeyword, statusFilter, priorityFilter]);

  useEffect(() => {
    if (activeTab !== 'MY_TICKETS') return;
    let active = true;
    api.getMyTickets({
      status: statusFilter || undefined,
      priority: priorityFilter || undefined,
      keyword: searchKeyword.trim() || undefined,
      page: 0,
      size: 50,
    }).then(
      (res) => {
        if (!active) return;
        setTickets(res.content || []);
        setIsLoading(false);
      },
      (err: any) => {
        if (!active) return;
        setErrorMessage(err.message || 'Failed to load tickets');
        setIsLoading(false);
      }
    );
    return () => {
      active = false;
    };
  }, [activeTab, searchKeyword, statusFilter, priorityFilter]);

  const handleFileSelect = (e: React.ChangeEvent<HTMLInputElement>) => {
    if (!e.target.files) return;
    const selected = Array.from(e.target.files);
    setErrorMessage(null);

    if (attachments.length + selected.length > 5) {
      setErrorMessage('Maximum 5 image attachments permitted per ticket (FR-02).');
      return;
    }

    const validFiles: File[] = [];
    const validPreviews: string[] = [];
    const rejectedMessages: string[] = [];

    for (const f of selected) {
      if (f.size > 10 * 1024 * 1024) {
        rejectedMessages.push(`File ${f.name} exceeds the 10MB limit (FR-02).`);
        continue;
      }
      if (!['image/png', 'image/jpeg', 'image/gif', 'image/webp'].includes(f.type)) {
        rejectedMessages.push(`File ${f.name} is not an allowed image type (PNG, JPG, GIF, WEBP).`);
        continue;
      }
      validFiles.push(f);
      validPreviews.push(URL.createObjectURL(f));
    }

    if (rejectedMessages.length > 0) {
      setErrorMessage(rejectedMessages.join(' '));
    }

    setAttachments(prev => [...prev, ...validFiles]);
    setAttachmentPreviews(prev => [...prev, ...validPreviews]);
    e.target.value = '';
  };

  const removeAttachment = (index: number) => {
    const targetUrl = attachmentPreviews[index];
    if (targetUrl) {
      URL.revokeObjectURL(targetUrl);
    }
    setAttachments(prev => prev.filter((_, i) => i !== index));
    setAttachmentPreviews(prev => prev.filter((_, i) => i !== index));
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setErrorMessage(null);
    setFieldErrors({});
    setSubmissionSuccess(null);
    setIsLoading(true);

    try {
      const res = await api.submitTicket(
        title,
        description,
        submissionType,
        affectedArea,
        affectedService,
        attachments
      );
      setSubmissionSuccess(`Ticket submitted successfully! Assigned ID: ${res.ticketNumber}`);
      attachmentPreviews.forEach((url) => URL.revokeObjectURL(url));
      setTitle('');
      setDescription('');
      setAffectedArea('');
      setAffectedService('');
      setAttachments([]);
      setAttachmentPreviews([]);
    } catch (err: any) {
      if (err instanceof ApiError && Object.keys(err.fieldErrors).length > 0) {
        setFieldErrors(err.fieldErrors);
      }
      setErrorMessage(err.message || 'Failed to submit ticket');
    } finally {
      setIsLoading(false);
    }
  };

  const openTicketDetail = async (id: number) => {
    setDetailError(null);
    setPendingTransition(null);
    setTransitionReason('');
    try {
      const detail = await api.getTicketDetail(id);
      setSelectedTicket(detail);
    } catch (err: any) {
      setErrorMessage(err.message || 'Could not load ticket details');
    }
  };

  const handleAddComment = async () => {
    if (!selectedTicket || !commentText.trim()) return;
    setDetailError(null);
    try {
      await api.addComment(selectedTicket.id, commentText, false);
      setCommentText('');
      openTicketDetail(selectedTicket.id);
      void loadMyTickets();
    } catch (err: any) {
      setDetailError(err.message || 'Failed to add comment');
    }
  };

  const handleUploadMoreAttachments = async (e: React.ChangeEvent<HTMLInputElement>) => {
    if (!selectedTicket || !e.target.files || e.target.files.length === 0) return;
    const files = Array.from(e.target.files);
    setDetailError(null);
    try {
      await api.addAttachments(selectedTicket.id, files);
      await openTicketDetail(selectedTicket.id);
    } catch (err: any) {
      setDetailError(err.message || 'Failed to upload attachments');
    } finally {
      e.target.value = '';
    }
  };

  const confirmLifecycleTransition = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedTicket || !pendingTransition || !transitionReason.trim()) return;
    setDetailError(null);
    try {
      const updated = await api.transitionTicket(
        selectedTicket.id,
        pendingTransition,
        transitionReason.trim(),
        undefined,
        undefined,
        undefined,
        selectedTicket.version
      );
      setSelectedTicket(updated);
      setPendingTransition(null);
      setTransitionReason('');
      void loadMyTickets();
    } catch (err: any) {
      setDetailError(err.message || `Failed to move ticket to ${pendingTransition}`);
    }
  };

  const handleConfirmClosure = async () => {
    if (!selectedTicket || isClosingTicket) return;
    setIsClosingTicket(true);
    setDetailError(null);
    try {
      const updated = await api.transitionTicket(
        selectedTicket.id,
        'CLOSED',
        'Requester confirmed resolution and closed ticket',
        undefined,
        undefined,
        undefined,
        selectedTicket.version
      );
      setSelectedTicket(updated);
      setPendingTransition(null);
      setTransitionReason('');
      void loadMyTickets();
    } catch (err: any) {
      setDetailError(err.message || 'Failed to confirm ticket closure');
    } finally {
      setIsClosingTicket(false);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1500)' }}>
      {/* Header & Tab Switcher */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 'var(--space-1000)' }}>
        <h1 style={{ fontSize: 'var(--fs-1750)', fontWeight: 700, margin: 0 }}>My Support Portal</h1>
        <div style={{ display: 'flex', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
          <button
            type="button"
            onClick={() => setActiveTab('SUBMIT')}
            aria-pressed={activeTab === 'SUBMIT'}
            className={`tab-btn is-outlined${activeTab === 'SUBMIT' ? ' is-active' : ''}`}
          >
            <Plus size={16} aria-hidden="true" />
            Raise New Issue / Bug
          </button>
          <button
            type="button"
            onClick={() => setActiveTab('MY_TICKETS')}
            aria-pressed={activeTab === 'MY_TICKETS'}
            className={`tab-btn is-outlined${activeTab === 'MY_TICKETS' ? ' is-active' : ''}`}
          >
            <FileText size={16} aria-hidden="true" />
            My Submissions &amp; Status
          </button>
        </div>
      </div>

      {/* View 1: Single-Screen Submission */}
      {activeTab === 'SUBMIT' && (
        <div className="card" style={{ padding: 'var(--space-2000)', maxWidth: 900, margin: '0 auto', width: '100%' }}>
          <div style={{ marginBottom: 'var(--space-1500)' }}>
            <h2 style={{ fontSize: 'var(--fs-1500)', marginBottom: 'var(--space-250)' }}>Submit a Support Request or Bug</h2>
            <p style={{ color: 'var(--text-secondary)', fontSize: 'var(--fs-875)' }}>
              Your ticket will be immediately acknowledged, analyzed by AI classification, and assigned to the relevant engineering team.
            </p>
          </div>

          {submissionSuccess && (
            <div className="notice notice-success" role="status">
              <CheckCircle2 size={20} aria-hidden="true" />
              <span>{submissionSuccess}</span>
            </div>
          )}

          {errorMessage && (
            <div className="notice notice-error" role="alert">
              <AlertCircle size={20} aria-hidden="true" />
              <span>{errorMessage}</span>
            </div>
          )}

          <form onSubmit={handleSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1250)' }}>
            {/* Type selector */}
            <fieldset style={{ border: 'none', padding: 0, margin: 0 }}>
              <legend style={{ fontWeight: 600, fontSize: 'var(--fs-812)', marginBottom: 'var(--space-375)', color: 'var(--text-secondary)' }}>
                Submission Type
              </legend>
              <div style={{ display: 'flex', gap: 'var(--space-1000)', flexWrap: 'wrap' }}>
                {(['BUG', 'INCIDENT', 'REQUEST', 'OTHER'] as TicketType[]).map(type => (
                  <label key={type} style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 'var(--space-400)',
                    cursor: 'pointer',
                    fontWeight: submissionType === type ? 600 : 400,
                    color: submissionType === type ? 'var(--primary)' : 'var(--text-secondary)'
                  }}>
                    <input
                      type="radio"
                      name="submissionType"
                      checked={submissionType === type}
                      onChange={() => setSubmissionType(type)}
                    />
                    {type}
                  </label>
                ))}
              </div>
            </fieldset>

            {/* Title */}
            <div>
              <label htmlFor="ticket-title">Title / Summary (Clear and concise)</label>
              <input
                id="ticket-title"
                className={`input${fieldErrors.title ? ' input-invalid' : ''}`}
                type="text"
                placeholder="e.g. VPN disconnecting every 10 minutes during video calls"
                value={title}
                onChange={e => {
                  setTitle(e.target.value);
                  if (fieldErrors.title) {
                    setFieldErrors(prev => {
                      const next = { ...prev };
                      delete next.title;
                      return next;
                    });
                  }
                }}
                aria-invalid={fieldErrors.title ? true : undefined}
                aria-describedby={fieldErrors.title ? 'ticket-title-error' : undefined}
                maxLength={255}
                required
              />
              {fieldErrors.title && (
                <span id="ticket-title-error" className="field-error">{fieldErrors.title}</span>
              )}
            </div>

            {/* Area & Service */}
            <div className="grid-2">
              <div>
                <label htmlFor="affected-area">Affected Area</label>
                <input
                  id="affected-area"
                  className="input"
                  type="text"
                  value={affectedArea}
                  onChange={e => setAffectedArea(e.target.value)}
                  placeholder="e.g. IT Infrastructure"
                />
              </div>
              <div>
                <label htmlFor="affected-service">Affected Service / Application</label>
                <input
                  id="affected-service"
                  className="input"
                  type="text"
                  value={affectedService}
                  onChange={e => setAffectedService(e.target.value)}
                  placeholder="e.g. GlobalProtect VPN"
                />
              </div>
            </div>

            {/* Description */}
            <div>
              <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 'var(--space-375)' }}>
                <label htmlFor="ticket-desc">Detailed Description &amp; Steps to Reproduce</label>
                <span style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>{description.length} / 10,000</span>
              </div>
              <textarea
                id="ticket-desc"
                className={`textarea${fieldErrors.description ? ' input-invalid' : ''}`}
                rows={5}
                placeholder="Describe what occurred, error codes, and the business impact..."
                value={description}
                onChange={e => {
                  setDescription(e.target.value);
                  if (fieldErrors.description) {
                    setFieldErrors(prev => {
                      const next = { ...prev };
                      delete next.description;
                      return next;
                    });
                  }
                }}
                aria-invalid={fieldErrors.description ? true : undefined}
                aria-describedby={fieldErrors.description ? 'ticket-desc-error' : undefined}
                maxLength={10000}
                required
              />
              {fieldErrors.description && (
                <span id="ticket-desc-error" className="field-error">{fieldErrors.description}</span>
              )}
            </div>

            {/* Image Attachments Dropzone (FR-02) */}
            <div>
              <label>Screenshots &amp; Visual Evidence (Up to 5 images, max 10MB each)</label>
              <div style={{
                border: '2px dashed var(--border-subtle)',
                borderRadius: 'var(--radius-md)',
                padding: 'var(--space-1500)',
                textAlign: 'center',
                background: 'var(--bg-primary)',
                cursor: 'pointer',
                position: 'relative'
              }}>
                <input
                  type="file"
                  multiple
                  aria-label="Attach screenshots"
                  accept="image/png,image/jpeg,image/gif,image/webp"
                  onChange={handleFileSelect}
                  style={{
                    position: 'absolute',
                    top: 0,
                    left: 0,
                    width: '100%',
                    height: '100%',
                    opacity: 0,
                    cursor: 'pointer'
                  }}
                />
                <UploadCloud size={32} color="var(--primary)" style={{ margin: '0 auto var(--space-500) auto' }} />
                <div style={{ fontWeight: 600, fontSize: 'var(--fs-875)', color: 'var(--text-primary)' }}>
                  Click or drag images here to attach
                </div>
                <div style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-750)', marginTop: 'var(--space-250)' }}>
                  Supported formats: PNG, JPG, GIF, WEBP
                </div>
              </div>

              {/* Attachment Thumbnails */}
              {attachmentPreviews.length > 0 && (
                <div style={{ display: 'flex', gap: 'var(--space-1000)', marginTop: 'var(--space-1000)', flexWrap: 'wrap' }}>
                  {attachmentPreviews.map((preview, i) => (
                    <div key={i} style={{
                      position: 'relative',
                      width: 80,
                      height: 80,
                      borderRadius: 'var(--radius-sm)',
                      overflow: 'hidden',
                      border: '1px solid var(--border-subtle)'
                    }}>
                      <img src={preview} alt="Attachment preview" style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
                      <button
                        type="button"
                        onClick={() => removeAttachment(i)}
                        aria-label={`Remove attachment ${i + 1}`}
                        className="icon-btn-hit"
                        style={{
                          position: 'absolute',
                          top: 0,
                          right: 0,
                          background: 'var(--overlay-strong)',
                          color: 'var(--text-on-dark)',
                          border: 'none',
                          borderRadius: 'var(--radius-full)',
                          cursor: 'pointer',
                        }}
                      >
                        <X size={14} aria-hidden="true" />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Submit Button */}
            <div style={{ marginTop: 'var(--space-500)' }}>
              <button
                type="submit"
                disabled={isLoading}
                className="btn btn-primary"
                style={{ width: '100%', padding: 'var(--space-875)' }}
              >
                {isLoading ? (
                  <>
                    <RefreshCw size={18} className="animate-spin" />
                    Submitting Ticket...
                  </>
                ) : (
                  <>
                    <Send size={18} />
                    Submit Ticket (Instant Acknowledgement)
                  </>
                )}
              </button>
            </div>
          </form>
        </div>
      )}

      {/* View 2: My Tickets List */}
      {activeTab === 'MY_TICKETS' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
          {errorMessage && (
            <div className="notice notice-error" role="alert">
              <AlertCircle size={20} aria-hidden="true" />
              <span>{errorMessage}</span>
            </div>
          )}
          {/* Search bar & server-side filters (FR-35) */}
          <div style={{ display: 'flex', gap: 'var(--space-750)', alignItems: 'center', flexWrap: 'wrap' }}>
            <div style={{ position: 'relative', flex: 1, minWidth: 220 }}>
              <Search size={18} style={{ position: 'absolute', left: 12, top: 11, color: 'var(--text-muted)' }} />
              <input
                className="input"
                style={{ paddingLeft: 'var(--space-2500)' }}
                aria-label="Search by ticket ID, summary, or keyword"
                placeholder="Search by ticket ID, summary, or keyword..."
                value={searchKeyword}
                onChange={e => setSearchKeyword(e.target.value)}
              />
            </div>
            <select
              aria-label="Filter my tickets by status"
              className="input"
              style={{ width: 'auto' }}
              value={statusFilter}
              onChange={e => setStatusFilter(e.target.value)}
            >
              <option value="">All Statuses</option>
              <option value="SUBMITTED">Submitted</option>
              <option value="MANUAL_TRIAGE">Manual Triage</option>
              <option value="ASSIGNMENT_PENDING">Assignment Pending</option>
              <option value="ASSIGNED">Assigned</option>
              <option value="IN_PROGRESS">In Progress</option>
              <option value="PENDING_REQUESTER">Pending Requester</option>
              <option value="RESOLVED">Resolved</option>
              <option value="CLOSED">Closed</option>
              <option value="REOPENED">Reopened</option>
              <option value="CANCELLED">Cancelled</option>
            </select>
            <select
              aria-label="Filter my tickets by priority"
              className="input"
              style={{ width: 'auto' }}
              value={priorityFilter}
              onChange={e => setPriorityFilter(e.target.value)}
            >
              <option value="">All Priorities</option>
              <option value="P1">P1</option>
              <option value="P2">P2</option>
              <option value="P3">P3</option>
              <option value="P4">P4</option>
            </select>
            <button onClick={loadMyTickets} className="btn btn-secondary">
              <RefreshCw size={16} />
              Refresh
            </button>
          </div>

          {/* Tickets Cards */}
          <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-750)' }}>
            {tickets.length === 0 ? (
              <div className="glass-card" style={{ padding: 'var(--space-3000)', textAlign: 'center', color: 'var(--text-muted)' }}>
                No support tickets found matching your query.
              </div>
            ) : (
              tickets.map(t => (
                <button
                  type="button"
                  key={t.id}
                  onClick={() => openTicketDetail(t.id)}
                  className="list-item list-item-row"
                >
                  <div style={{ flex: 1, minWidth: 280 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', marginBottom: 'var(--space-250)' }}>
                      <span style={{ fontFamily: 'monospace', fontWeight: 700, color: 'var(--text-accent)' }}>
                        {t.ticketNumber}
                      </span>
                      <span className="badge badge-status">{t.status}</span>
                      {t.priority && (
                        <span className={`badge badge-${t.priority.toLowerCase()}`}>{t.priority}</span>
                      )}
                      {t.slaAtRisk && <span className="badge badge-risk">SLA at Risk</span>}
                    </div>
                    <div style={{ fontWeight: 600, fontSize: 'var(--fs-1000)', color: 'var(--text-primary)' }}>{t.title}</div>
                    <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-secondary)', marginTop: 'var(--space-250)' }}>
                      Assigned: {t.departmentName || t.assignedTeam || 'Triage Queue'} {t.assignedUserName && <> • {t.assignedUserName}</>}
                    </div>
                  </div>

                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-1000)' }}>
                    <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', textAlign: 'right' }}>
                      {new Date(t.createdAt).toLocaleDateString()} {new Date(t.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                    </div>
                  </div>
                </button>
              ))
            )}
          </div>
        </div>
      )}

      {/* Ticket Details Modal / Drawer */}
      <ModalDialog
        isOpen={Boolean(selectedTicket)}
        onClose={() => {
          setSelectedTicket(null);
          setDetailError(null);
          setPendingTransition(null);
          setTransitionReason('');
        }}
        title={selectedTicket ? `${selectedTicket.ticketNumber}: ${selectedTicket.title}` : 'Ticket Details'}
        maxWidth="750px"
      >
        {selectedTicket && (
          <div style={{ position: 'relative' }}>
            <button
              type="button"
              onClick={() => {
                setSelectedTicket(null);
                setDetailError(null);
                setPendingTransition(null);
                setTransitionReason('');
              }}
              aria-label="Close ticket details"
              className="icon-btn-hit"
              style={{
                position: 'absolute',
                top: '-3rem',
                right: 0,
                background: 'transparent',
                border: 'none',
                color: 'var(--text-muted)',
                cursor: 'pointer'
              }}
            >
              <X size={20} aria-hidden="true" />
            </button>

            {detailError && (
              <div className="notice notice-error" role="alert" style={{ marginBottom: 'var(--space-1000)' }}>
                <AlertCircle size={18} aria-hidden="true" />
                <span>{detailError}</span>
              </div>
            )}

            <div style={{ display: 'flex', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)', alignItems: 'center', flexWrap: 'wrap' }}>
              <span className="badge badge-status">{selectedTicket.status}</span>
              {selectedTicket.priority && (
                <span className={`badge badge-${selectedTicket.priority.toLowerCase()}`}>{selectedTicket.priority}</span>
              )}
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 'var(--space-750)', marginBottom: 'var(--space-1000)', fontSize: 'var(--fs-812)' }}>
              <div>
                <span style={{ color: 'var(--text-muted)' }}>Assigned Department: </span>
                <span style={{ fontWeight: 600 }}>{selectedTicket.departmentName || selectedTicket.assignedTeam || 'Triage Queue'}</span>
              </div>
              <div>
                <span style={{ color: 'var(--text-muted)' }}>Assigned Resolver: </span>
                <span style={{ fontWeight: 600 }}>{selectedTicket.assignedUserName || 'Unassigned'}</span>
              </div>
            </div>

            <div style={{
              background: 'var(--bg-primary)',
              padding: 'var(--space-1000)',
              borderRadius: 'var(--radius-md)',
              fontSize: 'var(--fs-875)',
              whiteSpace: 'pre-wrap',
              marginBottom: 'var(--space-1500)',
              border: '1px solid var(--border-subtle)',
              color: 'var(--text-primary)'
            }}>
              {selectedTicket.description}
            </div>

            {/* Attached Visual Evidence (F-5A1-02) */}
            <TicketAttachmentsView
              attachments={selectedTicket.attachments}
              ticketNumber={selectedTicket.ticketNumber}
            />

            {!['CLOSED', 'CANCELLED', 'REJECTED', 'DUPLICATE'].includes(selectedTicket.status) && (
              <div style={{ marginBottom: 'var(--space-1000)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)' }}>
                <div>
                  <button
                    type="button"
                    onClick={() => addMoreFileInputRef.current?.click()}
                    className="btn btn-secondary btn-sm"
                  >
                    <UploadCloud size={14} aria-hidden="true" /> Add Screenshots
                  </button>
                  <input
                    ref={addMoreFileInputRef}
                    type="file"
                    multiple
                    accept="image/png,image/jpeg,image/gif,image/webp"
                    onChange={handleUploadMoreAttachments}
                    className="sr-only"
                    tabIndex={-1}
                    aria-label="Add screenshots to ticket"
                  />
                </div>
                {selectedTicket.status !== 'RESOLVED' && (
                  <button
                    type="button"
                    onClick={() => {
                      setPendingTransition('CANCELLED');
                      setTransitionReason('');
                    }}
                    className="btn btn-secondary btn-sm"
                  >
                    Cancel Ticket
                  </button>
                )}
              </div>
            )}

            {(selectedTicket.status === 'RESOLVED' || selectedTicket.status === 'CLOSED') && (
              <div style={{ marginBottom: 'var(--space-1000)', padding: 'var(--space-1000)', background: 'var(--bg-accent)', borderRadius: 'var(--radius-md)', border: '1px solid var(--success-border)' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                  <div>
                    <div style={{ fontWeight: 700, fontSize: 'var(--fs-875)', color: 'var(--primary)' }}>
                      Resolution ({selectedTicket.rootCauseCategory || 'COMPLETED'})
                    </div>
                    <div style={{ fontSize: 'var(--fs-850)', color: 'var(--text-primary)', marginTop: 'var(--space-200)' }}>
                      {selectedTicket.resolutionSummary || 'Issue resolved.'}
                    </div>
                  </div>
                  <div style={{ display: 'flex', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                    {selectedTicket.status === 'RESOLVED' && (
                      <button
                        type="button"
                        onClick={handleConfirmClosure}
                        disabled={isClosingTicket}
                        className="btn btn-secondary btn-sm"
                      >
                        {isClosingTicket ? 'Closing...' : 'Confirm & Close Ticket'}
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => {
                        setPendingTransition('REOPENED');
                        setTransitionReason('');
                      }}
                      className="btn btn-primary btn-sm"
                    >
                      Reopen Ticket
                    </button>
                  </div>
                </div>
              </div>
            )}

            {pendingTransition && (
              <form
                onSubmit={confirmLifecycleTransition}
                style={{
                  marginBottom: 'var(--space-1000)',
                  padding: 'var(--space-1000)',
                  background: 'var(--bg-primary)',
                  borderRadius: 'var(--radius-md)',
                  border: '1px solid var(--border-subtle)',
                  display: 'flex',
                  flexDirection: 'column',
                  gap: 'var(--space-500)',
                }}
              >
                <label htmlFor="requester-transition-reason">
                  {pendingTransition === 'CANCELLED'
                    ? 'Mandatory cancellation reason (FR-34)'
                    : 'Reason for reopening this ticket'}
                </label>
                <input
                  id="requester-transition-reason"
                  className="input"
                  value={transitionReason}
                  onChange={e => setTransitionReason(e.target.value)}
                  required
                />
                <div style={{ display: 'flex', gap: 'var(--space-500)', justifyContent: 'flex-end', flexWrap: 'wrap' }}>
                  <button
                    type="button"
                    onClick={() => {
                      setPendingTransition(null);
                      setTransitionReason('');
                    }}
                    className="btn btn-secondary btn-sm"
                  >
                    Back
                  </button>
                  <button type="submit" className="btn btn-primary btn-sm">
                    {pendingTransition === 'CANCELLED' ? 'Confirm Cancellation' : 'Confirm Reopen'}
                  </button>
                </div>
              </form>
            )}

            {selectedTicket.duplicateOfTicketNumber && (
              <div style={{ marginBottom: 'var(--space-1000)', fontSize: 'var(--fs-812)', color: 'var(--text-secondary)' }}>
                <b>Marked Duplicate Of:</b> {selectedTicket.duplicateOfTicketNumber}
              </div>
            )}

            {(selectedTicket.responseDeadline || selectedTicket.resolutionDeadline) && (
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 'var(--space-750)', marginBottom: 'var(--space-1250)', fontSize: 'var(--fs-750)', color: 'var(--text-secondary)' }}>
                {selectedTicket.responseDeadline && (
                  <div><b>Response Due:</b> {new Date(selectedTicket.responseDeadline).toLocaleString()}</div>
                )}
                {selectedTicket.resolutionDeadline && (
                  <div><b>Resolution Due:</b> {new Date(selectedTicket.resolutionDeadline).toLocaleString()}</div>
                )}
                {selectedTicket.slaPausedTotalSeconds > 0 && (
                  <div><b>SLA Paused:</b> {Math.round(selectedTicket.slaPausedTotalSeconds / 60)}m</div>
                )}
              </div>
            )}

            {/* Conversation Comments Thread */}
            <div style={{ marginBottom: 'var(--space-1500)' }}>
              <h4 style={{ fontSize: 'var(--fs-950)', marginBottom: 'var(--space-750)', display: 'flex', alignItems: 'center', gap: 'var(--space-400)', color: 'var(--text-primary)' }}>
                <MessageSquare size={16} />
                Activity &amp; Clarification Replies
              </h4>

              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}>
                {selectedTicket.comments && selectedTicket.comments.length > 0 ? (
                  selectedTicket.comments.map(c => (
                    <div key={c.id} style={{
                      background: 'var(--bg-primary)',
                      padding: 'var(--space-750) var(--space-1000)',
                      borderRadius: 'var(--radius-md)',
                      border: '1px solid var(--border-subtle)',
                      fontSize: 'var(--fs-812)'
                    }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 'var(--space-250)' }}>
                        <span style={{ fontWeight: 600, color: 'var(--text-primary)' }}>{c.authorName} ({c.authorRole || c.authorUsername || 'USER'})</span>
                        <span style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-700)' }}>
                          {new Date(c.createdAt).toLocaleTimeString()}
                        </span>
                      </div>
                      <div style={{ color: 'var(--text-secondary)' }}>{c.commentText}</div>
                    </div>
                  ))
                ) : (
                  <div style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-812)' }}>No public replies yet.</div>
                )}
              </div>

              {/* Add Comment Input */}
              <div style={{ display: 'flex', gap: 'var(--space-500)' }}>
                <input
                  className="input"
                  aria-label="Clarification or response to engineer"
                  placeholder="Provide clarification or response to engineer..."
                  value={commentText}
                  onChange={e => setCommentText(e.target.value)}
                />
                <button onClick={handleAddComment} className="btn btn-primary btn-sm">
                  <Send size={14} />
                  Reply
                </button>
              </div>
            </div>

            {/* Lifecycle Transition History (F-12) */}
            <div style={{ marginTop: 'var(--space-1500)' }}>
              <TicketHistoryView ticketId={selectedTicket.id} />
            </div>
          </div>
        )}
      </ModalDialog>
    </div>
  );
};





