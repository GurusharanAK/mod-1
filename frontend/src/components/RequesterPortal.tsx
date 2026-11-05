import React, { useState, useEffect, useCallback } from 'react';
import { api } from '../services/api';
import type { TicketDetail, TicketSummary, TicketType } from '../types';
import { TicketHistoryView } from './TicketHistoryView';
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

  // Form State
  const [title, setTitle] = useState('');
  const [description, setDescription] = useState('');
  const [submissionType, setSubmissionType] = useState<TicketType>('BUG');
  const [affectedArea, setAffectedArea] = useState('Production Operations');
  const [affectedService, setAffectedService] = useState('Web Application Dashboard');
  const [attachments, setAttachments] = useState<File[]>([]);
  const [attachmentPreviews, setAttachmentPreviews] = useState<string[]>([]);
  const [submissionSuccess, setSubmissionSuccess] = useState<string | null>(null);
  const [errorMessage, setErrorMessage] = useState<string | null>(null);

  // Comments State
  const [commentText, setCommentText] = useState('');

  const loadMyTickets = useCallback(async () => {
    setIsLoading(true);
    try {
      const res = await api.getMyTickets();
      let list = res.content || [];
      if (searchKeyword.trim()) {
        const kw = searchKeyword.toLowerCase();
        list = list.filter(t => t.title.toLowerCase().includes(kw) || t.ticketNumber.toLowerCase().includes(kw));
      }
      setTickets(list);
    } catch (err: any) {
      setErrorMessage(err.message || 'Failed to load tickets');
    } finally {
      setIsLoading(false);
    }
  }, [searchKeyword]);

  useEffect(() => {
    if (activeTab !== 'MY_TICKETS') return;
    let active = true;
    api.getMyTickets().then(
      (res) => {
        if (!active) return;
        let list = res.content || [];
        if (searchKeyword.trim()) {
          const kw = searchKeyword.toLowerCase();
          list = list.filter(t => t.title.toLowerCase().includes(kw) || t.ticketNumber.toLowerCase().includes(kw));
        }
        setTickets(list);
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
  }, [activeTab, searchKeyword]);

  const handleFileSelect = (e: React.ChangeEvent<HTMLInputElement>) => {
    if (!e.target.files) return;
    const selected = Array.from(e.target.files);

    if (attachments.length + selected.length > 5) {
      alert('Maximum 5 image attachments permitted per ticket (FR-02).');
      return;
    }

    const validFiles: File[] = [];
    const validPreviews: string[] = [];

    for (const f of selected) {
      if (f.size > 10 * 1024 * 1024) {
        alert(`File ${f.name} exceeds the 10MB limit (FR-02).`);
        continue;
      }
      if (!['image/png', 'image/jpeg', 'image/gif', 'image/webp'].includes(f.type)) {
        alert(`File ${f.name} is not an allowed image type (PNG, JPG, GIF, WEBP).`);
        continue;
      }
      validFiles.push(f);
      validPreviews.push(URL.createObjectURL(f));
    }

    setAttachments(prev => [...prev, ...validFiles]);
    setAttachmentPreviews(prev => [...prev, ...validPreviews]);
  };

  const removeAttachment = (index: number) => {
    setAttachments(prev => prev.filter((_, i) => i !== index));
    setAttachmentPreviews(prev => prev.filter((_, i) => i !== index));
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setErrorMessage(null);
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
      setTitle('');
      setDescription('');
      setAttachments([]);
      setAttachmentPreviews([]);
    } catch (err: any) {
      setErrorMessage(err.message || 'Failed to submit ticket');
    } finally {
      setIsLoading(false);
    }
  };

  const openTicketDetail = async (id: number) => {
    try {
      const detail = await api.getTicketDetail(id);
      setSelectedTicket(detail);
    } catch (err: any) {
      alert(err.message || 'Could not load ticket details');
    }
  };

  const handleAddComment = async () => {
    if (!selectedTicket || !commentText.trim()) return;
    try {
      await api.addComment(selectedTicket.id, commentText, false);
      setCommentText('');
      // Reload detail
      openTicketDetail(selectedTicket.id);
    } catch (err: any) {
      alert(err.message || 'Failed to add comment');
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: '1.5rem' }}>
      {/* Tab Switcher */}
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
        <div style={{ display: 'flex', gap: '0.5rem' }}>
          <button
            onClick={() => setActiveTab('SUBMIT')}
            className="btn"
            style={{
              background: activeTab === 'SUBMIT' ? 'var(--primary)' : 'var(--bg-card)',
              color: '#fff',
              border: '1px solid var(--border-card)'
            }}
          >
            <Plus size={16} />
            Raise New Issue / Bug
          </button>
          <button
            onClick={() => setActiveTab('MY_TICKETS')}
            className="btn"
            style={{
              background: activeTab === 'MY_TICKETS' ? 'var(--primary)' : 'var(--bg-card)',
              color: '#fff',
              border: '1px solid var(--border-card)'
            }}
          >
            <FileText size={16} />
            My Submissions &amp; Status
          </button>
        </div>
      </div>

      {/* View 1: Single-Screen Submission */}
      {activeTab === 'SUBMIT' && (
        <div className="glass-card" style={{ padding: '2rem', maxWidth: 900, margin: '0 auto', width: '100%' }}>
          <div style={{ marginBottom: '1.5rem' }}>
            <h2 style={{ fontSize: '1.5rem', marginBottom: '0.25rem' }}>Submit a Support Request or Bug</h2>
            <p style={{ color: 'var(--text-secondary)', fontSize: '0.875rem' }}>
              Your ticket will be immediately acknowledged, analyzed by AI classification, and assigned to the relevant engineering team.
            </p>
          </div>

          {submissionSuccess && (
            <div style={{
              background: 'rgba(16, 185, 129, 0.15)',
              border: '1px solid rgba(16, 185, 129, 0.4)',
              color: '#34d399',
              padding: '1rem',
              borderRadius: 'var(--radius-md)',
              marginBottom: '1.5rem',
              display: 'flex',
              alignItems: 'center',
              gap: '0.75rem'
            }}>
              <CheckCircle2 size={20} />
              <span>{submissionSuccess}</span>
            </div>
          )}

          {errorMessage && (
            <div style={{
              background: 'rgba(239, 68, 68, 0.15)',
              border: '1px solid rgba(239, 68, 68, 0.4)',
              color: '#f87171',
              padding: '1rem',
              borderRadius: 'var(--radius-md)',
              marginBottom: '1.5rem',
              display: 'flex',
              alignItems: 'center',
              gap: '0.75rem'
            }}>
              <AlertCircle size={20} />
              <span>{errorMessage}</span>
            </div>
          )}

          <form onSubmit={handleSubmit} style={{ display: 'flex', flexDirection: 'column', gap: '1.25rem' }}>
            {/* Type selector */}
            <div>
              <label>Submission Type</label>
              <div style={{ display: 'flex', gap: '1rem' }}>
                {(['BUG', 'INCIDENT', 'REQUEST', 'OTHER'] as TicketType[]).map(type => (
                  <label key={type} style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: '0.4rem',
                    cursor: 'pointer',
                    color: submissionType === type ? '#fff' : 'var(--text-secondary)'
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
            </div>

            {/* Title */}
            <div>
              <label htmlFor="ticket-title">Title / Summary (Clear and concise)</label>
              <input
                id="ticket-title"
                className="input"
                type="text"
                placeholder="e.g. VPN disconnecting every 10 minutes during video calls"
                value={title}
                onChange={e => setTitle(e.target.value)}
                maxLength={255}
                required
              />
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
              <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: '0.375rem' }}>
                <label htmlFor="ticket-desc">Detailed Description &amp; Steps to Reproduce</label>
                <span style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>{description.length} / 10,000</span>
              </div>
              <textarea
                id="ticket-desc"
                className="textarea"
                rows={5}
                placeholder="Describe what occurred, error codes, and the business impact..."
                value={description}
                onChange={e => setDescription(e.target.value)}
                maxLength={10000}
                required
              />
            </div>

            {/* Image Attachments Dropzone (FR-02) */}
            <div>
              <label>Screenshots &amp; Visual Evidence (Up to 5 images, max 10MB each)</label>
              <div style={{
                border: '2px dashed var(--border-subtle)',
                borderRadius: 'var(--radius-md)',
                padding: '1.5rem',
                textAlign: 'center',
                background: 'rgba(0,0,0,0.15)',
                cursor: 'pointer',
                position: 'relative'
              }}>
                <input
                  type="file"
                  multiple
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
                <UploadCloud size={32} color="#818cf8" style={{ margin: '0 auto 0.5rem auto' }} />
                <div style={{ fontWeight: 600, fontSize: '0.875rem' }}>
                  Click or drag images here to attach
                </div>
                <div style={{ color: 'var(--text-muted)', fontSize: '0.75rem', marginTop: '0.25rem' }}>
                  Supported formats: PNG, JPG, GIF, WEBP
                </div>
              </div>

              {/* Attachment Thumbnails */}
              {attachmentPreviews.length > 0 && (
                <div style={{ display: 'flex', gap: '1rem', marginTop: '1rem', flexWrap: 'wrap' }}>
                  {attachmentPreviews.map((preview, i) => (
                    <div key={i} style={{
                      position: 'relative',
                      width: 80,
                      height: 80,
                      borderRadius: 'var(--radius-sm)',
                      overflow: 'hidden',
                      border: '1px solid var(--border-card)'
                    }}>
                      <img src={preview} alt="Attachment preview" style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
                      <button
                        type="button"
                        onClick={() => removeAttachment(i)}
                        style={{
                          position: 'absolute',
                          top: 2,
                          right: 2,
                          background: 'rgba(0,0,0,0.7)',
                          color: '#fff',
                          border: 'none',
                          borderRadius: '50%',
                          width: 20,
                          height: 20,
                          cursor: 'pointer',
                          display: 'flex',
                          alignItems: 'center',
                          justifyContent: 'center'
                        }}
                      >
                        <X size={12} />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Submit Button */}
            <div style={{ marginTop: '0.5rem' }}>
              <button
                type="submit"
                disabled={isLoading}
                className="btn btn-primary"
                style={{ width: '100%', padding: '0.875rem' }}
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
        <div style={{ display: 'flex', flexDirection: 'column', gap: '1rem' }}>
          {/* Search bar */}
          <div style={{ display: 'flex', gap: '1rem', alignItems: 'center' }}>
            <div style={{ position: 'relative', flex: 1 }}>
              <Search size={18} style={{ position: 'absolute', left: 12, top: 11, color: 'var(--text-muted)' }} />
              <input
                className="input"
                style={{ paddingLeft: '2.5rem' }}
                placeholder="Search by ticket ID, summary, or keyword..."
                value={searchKeyword}
                onChange={e => setSearchKeyword(e.target.value)}
              />
            </div>
            <button onClick={loadMyTickets} className="btn btn-secondary">
              <RefreshCw size={16} />
              Refresh
            </button>
          </div>

          {/* Tickets Cards */}
          <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
            {tickets.length === 0 ? (
              <div className="glass-card" style={{ padding: '3rem', textAlign: 'center', color: 'var(--text-muted)' }}>
                No support tickets found matching your query.
              </div>
            ) : (
              tickets.map(t => (
                <div
                  key={t.id}
                  onClick={() => openTicketDetail(t.id)}
                  className="glass-card"
                  style={{
                    padding: '1.25rem 1.5rem',
                    cursor: 'pointer',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    flexWrap: 'wrap',
                    gap: '1rem'
                  }}
                >
                  <div style={{ flex: 1, minWidth: 280 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', marginBottom: '0.25rem' }}>
                      <span style={{ fontFamily: 'monospace', fontWeight: 700, color: 'var(--text-accent)' }}>
                        {t.ticketNumber}
                      </span>
                      <span className="badge badge-status">{t.status}</span>
                      {t.priority && (
                        <span className={`badge badge-${t.priority.toLowerCase()}`}>{t.priority}</span>
                      )}
                      {t.slaAtRisk && <span className="badge badge-risk">SLA at Risk</span>}
                    </div>
                    <div style={{ fontWeight: 600, fontSize: '1rem', color: '#fff' }}>{t.title}</div>
                    <div style={{ fontSize: '0.75rem', color: 'var(--text-secondary)', marginTop: '0.25rem' }}>
                      Assigned: {t.assignedTeam || 'Triage Queue'} {t.assignedUserName && `• ${t.assignedUserName}`}
                    </div>
                  </div>

                  <div style={{ display: 'flex', alignItems: 'center', gap: '1rem' }}>
                    <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)', textAlign: 'right' }}>
                      {new Date(t.createdAt).toLocaleDateString()} {new Date(t.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                    </div>
                  </div>
                </div>
              ))
            )}
          </div>
        </div>
      )}

      {/* Ticket Details Modal / Drawer */}
      {selectedTicket && (
        <div style={{
          position: 'fixed',
          top: 0,
          left: 0,
          width: '100%',
          height: '100%',
          background: 'rgba(0,0,0,0.7)',
          backdropFilter: 'blur(8px)',
          display: 'flex',
          justifyContent: 'center',
          alignItems: 'center',
          zIndex: 100,
          padding: '1rem'
        }}>
          <div className="glass-card" style={{
            maxWidth: 750,
            width: '100%',
            maxHeight: '90vh',
            overflowY: 'auto',
            padding: '2rem',
            position: 'relative'
          }}>
            <button
              onClick={() => setSelectedTicket(null)}
              style={{
                position: 'absolute',
                top: '1.25rem',
                right: '1.25rem',
                background: 'transparent',
                border: 'none',
                color: 'var(--text-muted)',
                cursor: 'pointer'
              }}
            >
              <X size={20} />
            </button>

            <div style={{ display: 'flex', gap: '0.5rem', marginBottom: '0.5rem', alignItems: 'center' }}>
              <span style={{ fontFamily: 'monospace', fontWeight: 700, fontSize: '1.125rem', color: 'var(--text-accent)' }}>
                {selectedTicket.ticketNumber}
              </span>
              <span className="badge badge-status">{selectedTicket.status}</span>
              {selectedTicket.priority && (
                <span className={`badge badge-${selectedTicket.priority.toLowerCase()}`}>{selectedTicket.priority}</span>
              )}
            </div>

            <h3 style={{ fontSize: '1.25rem', marginBottom: '1rem' }}>{selectedTicket.title}</h3>

            <div style={{
              background: 'rgba(0,0,0,0.25)',
              padding: '1rem',
              borderRadius: 'var(--radius-md)',
              fontSize: '0.875rem',
              whiteSpace: 'pre-wrap',
              marginBottom: '1.5rem',
              border: '1px solid var(--border-subtle)'
            }}>
              {selectedTicket.description}
            </div>

            {/* Conversation Comments Thread */}
            <div style={{ marginBottom: '1.5rem' }}>
              <h4 style={{ fontSize: '0.95rem', marginBottom: '0.75rem', display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                <MessageSquare size={16} />
                Activity &amp; Clarification Replies
              </h4>

              <div style={{ display: 'flex', flexDirection: 'column', gap: '0.5rem', marginBottom: '1rem' }}>
                {selectedTicket.comments && selectedTicket.comments.length > 0 ? (
                  selectedTicket.comments.map(c => (
                    <div key={c.id} style={{
                      background: 'rgba(255,255,255,0.03)',
                      padding: '0.75rem 1rem',
                      borderRadius: 'var(--radius-md)',
                      border: '1px solid var(--border-subtle)',
                      fontSize: '0.8125rem'
                    }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: '0.25rem' }}>
                        <span style={{ fontWeight: 600 }}>{c.authorName} ({c.authorRole})</span>
                        <span style={{ color: 'var(--text-muted)', fontSize: '0.7rem' }}>
                          {new Date(c.createdAt).toLocaleTimeString()}
                        </span>
                      </div>
                      <div style={{ color: 'var(--text-secondary)' }}>{c.commentText}</div>
                    </div>
                  ))
                ) : (
                  <div style={{ color: 'var(--text-muted)', fontSize: '0.8125rem' }}>No public replies yet.</div>
                )}
              </div>

              {/* Add Comment Input */}
              <div style={{ display: 'flex', gap: '0.5rem' }}>
                <input
                  className="input"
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
            <div style={{ marginTop: '1.5rem' }}>
              <TicketHistoryView ticketId={selectedTicket.id} />
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
