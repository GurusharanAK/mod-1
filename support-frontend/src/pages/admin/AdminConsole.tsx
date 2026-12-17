import React, { useState, useEffect, useCallback } from 'react';
import type {
  AdminMember,
  AuditLog,
  AuditVerificationResult,
  BusinessCalendar,
  SystemConfig,
  Department,
  Role,
  SlaPolicy,
  SlaPolicyDocument,
  CalendarHoliday,
  RoutingRule,
  NotificationRule,
  DeadLetterJob,
  FailedIntegration,
  TicketSummary,
  TicketDetail
} from '../../types';
import { api } from '../../services/api';
import { useAuth } from '../../hooks/useAuth';
import { ModalDialog } from '../../components/common/ModalDialog';
import { TicketHistoryView } from '../../components/ticket/TicketHistoryView';
import { TicketAttachmentsView } from '../../components/ticket/TicketAttachmentsView';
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
  Layers,
  UserCheck,
  Eye,
  MessageSquare,
  Lock,
  Send,
  Users,
  UserPlus,
  Copy,
  Check,
  Upload,
  Download,
  FileText
} from 'lucide-react';

const AVAILABLE_ROLES: { value: Role; label: string }[] = [
  { value: 'ROLE_REQUESTER', label: 'Requester' },
  { value: 'ROLE_SUPPORT_AGENT', label: 'Support Agent' },
  { value: 'ROLE_RESOLVER', label: 'Resolver' },
  { value: 'ROLE_ADMINISTRATOR', label: 'Administrator' },
];

const ROLE_LABELS: Record<Role, string> = {
  ROLE_REQUESTER: 'Requester',
  ROLE_SUPPORT_AGENT: 'Support Agent',
  ROLE_RESOLVER: 'Resolver',
  ROLE_ADMINISTRATOR: 'Administrator',
};

export const AdminConsole: React.FC = () => {
  const { user } = useAuth();
  const [activeTab, setActiveTab] = useState<'AUDIT' | 'TICKETS' | 'CONFIGS' | 'DEPTS' | 'SLA' | 'DLQ' | 'NOTIFICATIONS' | 'MEMBERS'>('AUDIT');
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

  // Departments & Routing Rules State
  const [departments, setDepartments] = useState<Department[]>([]);
  const [routingRules, setRoutingRules] = useState<RoutingRule[]>([]);
  const [isAddDeptModalOpen, setIsAddDeptModalOpen] = useState(false);
  const [newDeptCode, setNewDeptCode] = useState('');
  const [newDeptName, setNewDeptName] = useState('');
  const [newDeptDesc, setNewDeptDesc] = useState('');
  const [ruleName, setRuleName] = useState('');
  const [ruleCategoryPattern, setRuleCategoryPattern] = useState('');
  const [ruleKeywordPattern, setRuleKeywordPattern] = useState('');
  const [ruleTargetDeptId, setRuleTargetDeptId] = useState<number | ''>('');

  // SLA & Calendar State
  const [slaPolicies, setSlaPolicies] = useState<SlaPolicy[]>([]);
  const [calendars, setCalendars] = useState<BusinessCalendar[]>([]);
  const [selectedCalendarId, setSelectedCalendarId] = useState<number | ''>('');
  const [holidays, setHolidays] = useState<CalendarHoliday[]>([]);
  const [isAddHolidayModalOpen, setIsAddHolidayModalOpen] = useState(false);
  const [holidayDate, setHolidayDate] = useState('');
  const [holidayName, setHolidayName] = useState('');

  // DLQ & Queue Replay State
  const [dlqItems, setDlqItems] = useState<FailedIntegration[]>([]);
  const [deadLetterJobs, setDeadLetterJobs] = useState<DeadLetterJob[]>([]);
  const [retryingDlqId, setRetryingDlqId] = useState<number | null>(null);

  // Notification Rules State
  const [notificationRules, setNotificationRules] = useState<NotificationRule[]>([]);
  const [notifRuleName, setNotifRuleName] = useState('');
  const [notifEventType, setNotifEventType] = useState('TICKET_SUBMITTED');
  const [notifChannel, setNotifChannel] = useState('EMAIL');
  const [notifRecipientSpec, setNotifRecipientSpec] = useState('REQUESTER');

  // Ticket Queue & Ownership State
  const [adminTickets, setAdminTickets] = useState<TicketSummary[]>([]);
  const [ticketStatusFilter, setTicketStatusFilter] = useState<string>('ALL');
  const [ticketKeywordFilter, setTicketKeywordFilter] = useState<string>('');
  const [selectedAdminTicket, setSelectedAdminTicket] = useState<TicketDetail | null>(null);
  const [acceptingTicketId, setAcceptingTicketId] = useState<number | null>(null);
  const [adminCommentText, setAdminCommentText] = useState('');
  const [adminInternalComment, setAdminInternalComment] = useState(false);
  const [adminHistoryRefreshTrigger, setAdminHistoryRefreshTrigger] = useState(0);

  // Members Management State
  const [members, setMembers] = useState<AdminMember[]>([]);
  const [memberKeyword, setMemberKeyword] = useState('');
  const [isAddMemberModalOpen, setIsAddMemberModalOpen] = useState(false);
  const [newMemberName, setNewMemberName] = useState('');
  const [newMemberEmail, setNewMemberEmail] = useState('');
  const [newMemberDepartment, setNewMemberDepartment] = useState('');
  const [newMemberRoles, setNewMemberRoles] = useState<Role[]>(['ROLE_REQUESTER']);
  const [addMemberError, setAddMemberError] = useState<string | null>(null);
  const [createdCredentials, setCreatedCredentials] = useState<{
    email: string;
    fullName: string;
    temporaryPassword: string;
  } | null>(null);
  const [copiedTempPassword, setCopiedTempPassword] = useState(false);
  const [editingMember, setEditingMember] = useState<AdminMember | null>(null);
  const [editMemberRoles, setEditMemberRoles] = useState<Role[]>([]);
  const [editMemberError, setEditMemberError] = useState<string | null>(null);

  // SLA Policy Document State
  const [slaPolicyDocuments, setSlaPolicyDocuments] = useState<SlaPolicyDocument[]>([]);
  const [selectedPolicyFile, setSelectedPolicyFile] = useState<File | null>(null);
  const [uploadingPolicyDoc, setUploadingPolicyDoc] = useState(false);
  const [showPolicyPreview, setShowPolicyPreview] = useState(false);
  const [policyDocNotice, setPolicyDocNotice] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  const loadTabData = useCallback(async () => {
    setLoading(true);
    try {
      if (activeTab === 'AUDIT') {
        const res = await api.getAuditLogs(0, 50);
        setAuditLogs(res.content || []);
      } else if (activeTab === 'TICKETS') {
        const res = await api.getTickets({
          status: ticketStatusFilter !== 'ALL' ? ticketStatusFilter : undefined,
          keyword: ticketKeywordFilter.trim() || undefined,
          size: 100,
        });
        setAdminTickets(res.content || []);
      } else if (activeTab === 'CONFIGS') {
        const res = await api.getConfigs();
        setConfigs(res || []);
      } else if (activeTab === 'DEPTS') {
        const [depts, rules] = await Promise.all([
          api.getDepartments(),
          api.getRoutingRules().catch(() => [] as RoutingRule[]),
        ]);
        setDepartments(depts || []);
        setRoutingRules(rules || []);
      } else if (activeTab === 'SLA') {
        const [policies, cals, policyDocs] = await Promise.all([
          api.getSlaPolicies().catch(() => [] as SlaPolicy[]),
          api.getCalendars().catch(() => [] as BusinessCalendar[]),
          api.getSlaPolicyDocuments().catch(() => [] as SlaPolicyDocument[]),
        ]);
        const targetCalId = selectedCalendarId || cals.find(c => c.isDefault)?.id || cals[0]?.id || 1;
        const hols = await api.getCalendarHolidays(Number(targetCalId)).catch(() => [] as CalendarHoliday[]);
        setSlaPolicies(Array.isArray(policies) ? policies : []);
        setCalendars(Array.isArray(cals) ? cals : []);
        setSlaPolicyDocuments(Array.isArray(policyDocs) ? policyDocs : []);
        if (!selectedCalendarId && cals.length > 0) {
          setSelectedCalendarId(Number(targetCalId));
        }
        setHolidays(hols);
      } else if (activeTab === 'DLQ') {
        const [res, queueRes] = await Promise.all([
          api.getFailedIntegrations(0, 50),
          api.getDeadLetterJobs(0, 50).catch(() => ({ content: [] as DeadLetterJob[], totalElements: 0 })),
        ]);
        setDlqItems(res.content || []);
        setDeadLetterJobs(queueRes.content || []);
      } else if (activeTab === 'NOTIFICATIONS') {
        const rules = await api.getNotificationRules().catch(() => [] as NotificationRule[]);
        setNotificationRules(rules);
      } else if (activeTab === 'MEMBERS') {
        const [memberList, deptList] = await Promise.all([
          api.getAdminMembers(memberKeyword.trim() || undefined),
          departments.length === 0 ? api.getDepartments().catch(() => [] as Department[]) : Promise.resolve(departments),
        ]);
        setMembers(memberList || []);
        if (departments.length === 0) {
          setDepartments(deptList || []);
        }
      }
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to load administration data' });
    } finally {
      setLoading(false);
    }
  }, [activeTab, ticketStatusFilter, ticketKeywordFilter, selectedCalendarId, memberKeyword, departments]);

  useEffect(() => {
    let active = true;
    const fetchData = async () => {
      try {
        if (activeTab === 'AUDIT') {
          const res = await api.getAuditLogs(0, 50);
          if (active) setAuditLogs(res.content || []);
        } else if (activeTab === 'TICKETS') {
          const res = await api.getTickets({
            status: ticketStatusFilter !== 'ALL' ? ticketStatusFilter : undefined,
            keyword: ticketKeywordFilter.trim() || undefined,
            size: 100,
          });
          if (active) setAdminTickets(res.content || []);
        } else if (activeTab === 'CONFIGS') {
          const res = await api.getConfigs();
          if (active) setConfigs(res || []);
        } else if (activeTab === 'DEPTS') {
          const [depts, rules] = await Promise.all([
            api.getDepartments(),
            api.getRoutingRules().catch(() => [] as RoutingRule[]),
          ]);
          if (active) {
            setDepartments(depts || []);
            setRoutingRules(rules || []);
          }
        } else if (activeTab === 'SLA') {
          const [policies, cals, policyDocs] = await Promise.all([
            api.getSlaPolicies().catch(() => [] as SlaPolicy[]),
            api.getCalendars().catch(() => [] as BusinessCalendar[]),
            api.getSlaPolicyDocuments().catch(() => [] as SlaPolicyDocument[]),
          ]);
          const targetCalId = selectedCalendarId || cals.find(c => c.isDefault)?.id || cals[0]?.id || 1;
          const hols = await api.getCalendarHolidays(Number(targetCalId)).catch(() => [] as CalendarHoliday[]);
          if (active) {
            setSlaPolicies(Array.isArray(policies) ? policies : []);
            setCalendars(Array.isArray(cals) ? cals : []);
            setSlaPolicyDocuments(Array.isArray(policyDocs) ? policyDocs : []);
            if (!selectedCalendarId && cals.length > 0) {
              setSelectedCalendarId(Number(targetCalId));
            }
            setHolidays(hols);
          }
        } else if (activeTab === 'DLQ') {
          const [res, queueRes] = await Promise.all([
            api.getFailedIntegrations(0, 50),
            api.getDeadLetterJobs(0, 50).catch(() => ({ content: [] as DeadLetterJob[], totalElements: 0 })),
          ]);
          if (active) {
            setDlqItems(res.content || []);
            setDeadLetterJobs(queueRes.content || []);
          }
        } else if (activeTab === 'NOTIFICATIONS') {
          const rules = await api.getNotificationRules().catch(() => [] as NotificationRule[]);
          if (active) setNotificationRules(rules);
        } else if (activeTab === 'MEMBERS') {
          const [memberList, deptList] = await Promise.all([
            api.getAdminMembers(memberKeyword.trim() || undefined),
            api.getDepartments().catch(() => [] as Department[]),
          ]);
          if (active) {
            setMembers(memberList || []);
            if (deptList && deptList.length > 0) {
              setDepartments(deptList);
            }
          }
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
  }, [activeTab, ticketStatusFilter, ticketKeywordFilter, selectedCalendarId, memberKeyword]);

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
      const targetCalId = Number(selectedCalendarId || calendars.find(c => c.isDefault)?.id || calendars[0]?.id || 1);
      await api.addHoliday(targetCalId, holidayDate, holidayName.trim());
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

  const handleToggleDepartment = async (dept: Department) => {
    setLoading(true);
    try {
      await api.updateDepartment(dept.id, { isActive: !dept.isActive });
      setNotification({ type: 'success', message: `Department '${dept.code}' updated.` });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Department update failed' });
    } finally {
      setLoading(false);
    }
  };

  const handleCreateRoutingRule = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!ruleName.trim() || !ruleCategoryPattern.trim() || !ruleTargetDeptId) return;
    setLoading(true);
    try {
      await api.createRoutingRule({
        ruleName: ruleName.trim(),
        categoryPattern: ruleCategoryPattern.trim(),
        keywordPattern: ruleKeywordPattern.trim() || undefined,
        targetDepartmentId: Number(ruleTargetDeptId),
      });
      setRuleName('');
      setRuleCategoryPattern('');
      setRuleKeywordPattern('');
      setNotification({ type: 'success', message: 'Routing rule created.' });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to create routing rule' });
    } finally {
      setLoading(false);
    }
  };

  const handleDeleteRoutingRule = async (id: number) => {
    setLoading(true);
    try {
      await api.deleteRoutingRule(id);
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to delete routing rule' });
    } finally {
      setLoading(false);
    }
  };

  const handleDeleteHoliday = async (id: number) => {
    setLoading(true);
    try {
      await api.deleteHoliday(id);
      setNotification({ type: 'success', message: 'Holiday deleted.' });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to delete holiday' });
    } finally {
      setLoading(false);
    }
  };

  const handleReplayQueueJob = async (jobId: string) => {
    setLoading(true);
    try {
      await api.replayDeadLetterJob(jobId);
      setNotification({ type: 'success', message: `Replayed job ${jobId}` });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to replay queue job' });
    } finally {
      setLoading(false);
    }
  };

  const handleCreateNotificationRule = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!notifRuleName.trim() || !notifEventType.trim() || !notifRecipientSpec.trim()) return;
    setLoading(true);
    try {
      await api.createNotificationRule({
        ruleName: notifRuleName.trim(),
        eventType: notifEventType.trim(),
        channel: notifChannel,
        recipientSpec: notifRecipientSpec.trim(),
      });
      setNotifRuleName('');
      setNotification({ type: 'success', message: 'Notification rule created.' });
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to create notification rule' });
    } finally {
      setLoading(false);
    }
  };

  const handleDeleteNotificationRule = async (id: number) => {
    setLoading(true);
    try {
      await api.deleteNotificationRule(id);
      await loadTabData();
    } catch (err: any) {
      setNotification({ type: 'error', message: err.message || 'Failed to delete notification rule' });
    } finally {
      setLoading(false);
    }
  };

  const handleUploadSlaDocument = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedPolicyFile) return;
    setUploadingPolicyDoc(true);
    setPolicyDocNotice(null);
    try {
      const created = await api.uploadSlaPolicyDocument(selectedPolicyFile);
      setSelectedPolicyFile(null);
      setPolicyDocNotice({
        type: 'success',
        message: `Uploaded SLA policy v${created.versionNumber} (${created.fileName}, ${created.extractedCharCount} chars).`,
      });
      const docs = await api.getSlaPolicyDocuments().catch(() => [] as SlaPolicyDocument[]);
      setSlaPolicyDocuments(Array.isArray(docs) && docs.length > 0 ? docs : [created]);
    } catch (err: any) {
      setPolicyDocNotice({
        type: 'error',
        message: err?.message || 'Failed to upload SLA policy document',
      });
    } finally {
      setUploadingPolicyDoc(false);
    }
  };

  const handleActivateSlaDocument = async (doc: SlaPolicyDocument) => {
    setLoading(true);
    setPolicyDocNotice(null);
    try {
      await api.activateSlaPolicyDocument(doc.id);
      setPolicyDocNotice({
        type: 'success',
        message: `Activated SLA policy document v${doc.versionNumber} (${doc.fileName}).`,
      });
      const docs = await api.getSlaPolicyDocuments().catch(() => [] as SlaPolicyDocument[]);
      setSlaPolicyDocuments(Array.isArray(docs) ? docs : []);
    } catch (err: any) {
      setPolicyDocNotice({
        type: 'error',
        message: err?.message || 'Failed to activate SLA policy document',
      });
    } finally {
      setLoading(false);
    }
  };

  const handleDownloadSlaDocument = async (doc: SlaPolicyDocument) => {
    try {
      await api.downloadSlaPolicyDocument(doc.id, doc.fileName);
    } catch (err: any) {
      setPolicyDocNotice({
        type: 'error',
        message: err?.message || 'Failed to download SLA policy document',
      });
    }
  };

  const activePolicyDoc = Array.isArray(slaPolicyDocuments)
    ? slaPolicyDocuments.find(d => d.active) || null
    : null;

  const isTicketAcceptableForAdmin = (ticket: TicketSummary): boolean => {
    if (['ASSIGNMENT_PENDING', 'ASSIGNED', 'REOPENED'].includes(ticket.status)) {
      return true;
    }
    if (ticket.status === 'IN_PROGRESS') {
      const ownedByYou = Boolean(
        (ticket.assignedUserId && user?.id && ticket.assignedUserId === user.id)
        || (!ticket.assignedUserId && ticket.assignedUserName && user?.fullName && ticket.assignedUserName === user.fullName)
      );
      return !ownedByYou;
    }
    return false;
  };

  const isTicketOwnedByAdmin = (ticket: TicketSummary): boolean => {
    if (ticket.assignedUserId && user?.id) {
      return ticket.assignedUserId === user.id;
    }
    if (!ticket.assignedUserId && ticket.assignedUserName && user?.fullName) {
      return ticket.assignedUserName === user.fullName;
    }
    return false;
  };

  const handleOpenAdminTicketModal = async (ticket: TicketSummary) => {
    setLoading(true);
    try {
      const detail = await api.getTicketDetail(ticket.id);
      setSelectedAdminTicket(detail);
      setAdminHistoryRefreshTrigger(prev => prev + 1);
    } catch (err: any) {
      setNotification({ type: 'error', message: err?.message || 'Failed to load ticket details' });
    } finally {
      setLoading(false);
    }
  };

  const handleAdminAcceptTicket = async (ticket: TicketSummary) => {
    setAcceptingTicketId(ticket.id);
    try {
      const updated = await api.acceptTicket(ticket.id, ticket.version);
      setAdminTickets(prev => prev.map(t => (t.id === updated.id ? updated : t)));
      if (selectedAdminTicket?.id === updated.id) {
        setSelectedAdminTicket(updated);
      }
      setAdminHistoryRefreshTrigger(prev => prev + 1);
      setNotification({ type: 'success', message: `Ownership accepted for ${updated.ticketNumber}` });
      await loadTabData();
    } catch (err: any) {
      const status = err?.status ?? err?.response?.status;
      if (status === 409) {
        setNotification({
          type: 'error',
          message: err?.message || 'Ticket was modified or accepted concurrently. Refreshing queue...',
        });
        await loadTabData();
        if (selectedAdminTicket?.id === ticket.id) {
          const fresh = await api.getTicketDetail(ticket.id).catch(() => null);
          if (fresh) setSelectedAdminTicket(fresh);
        }
      } else {
        setNotification({ type: 'error', message: err?.message || 'Failed to accept ticket ownership' });
      }
    } finally {
      setAcceptingTicketId(null);
    }
  };

  const handleAdminAddComment = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedAdminTicket || !adminCommentText.trim()) return;
    setLoading(true);
    try {
      await api.addComment(selectedAdminTicket.id, adminCommentText.trim(), adminInternalComment);
      setAdminCommentText('');
      const refreshed = await api.getTicketDetail(selectedAdminTicket.id);
      setSelectedAdminTicket(refreshed);
      setNotification({ type: 'success', message: 'Comment added to ticket.' });
    } catch (err: any) {
      setNotification({ type: 'error', message: err?.message || 'Failed to post comment' });
    } finally {
      setLoading(false);
    }
  };

  const toggleRoleInList = (current: Role[], role: Role): Role[] =>
    current.includes(role) ? current.filter(r => r !== role) : [...current, role];

  const handleOpenAddMemberModal = () => {
    setAddMemberError(null);
    setNewMemberName('');
    setNewMemberEmail('');
    setNewMemberDepartment('');
    setNewMemberRoles(['ROLE_REQUESTER']);
    setIsAddMemberModalOpen(true);
  };

  const handleCreateMember = async (e: React.FormEvent) => {
    e.preventDefault();
    setAddMemberError(null);
    if (!newMemberName.trim() || !newMemberEmail.trim()) {
      setAddMemberError('Full name and email address are required.');
      return;
    }
    if (newMemberRoles.length === 0) {
      setAddMemberError('Please assign at least one role.');
      return;
    }
    setLoading(true);
    try {
      const res = await api.createAdminMember({
        name: newMemberName.trim(),
        email: newMemberEmail.trim(),
        roles: newMemberRoles,
        department: newMemberDepartment.trim() || undefined,
      });
      setIsAddMemberModalOpen(false);
      setNewMemberName('');
      setNewMemberEmail('');
      setNewMemberDepartment('');
      setNewMemberRoles(['ROLE_REQUESTER']);
      setNotification(null);
      setCopiedTempPassword(false);
      setCreatedCredentials({
        email: res.member.email,
        fullName: res.member.fullName,
        temporaryPassword: res.temporaryPassword,
      });
      await loadTabData();
    } catch (err: any) {
      setAddMemberError(err?.message || 'Failed to create member');
    } finally {
      setLoading(false);
    }
  };

  const handleCopyTempPassword = async () => {
    if (!createdCredentials?.temporaryPassword) return;
    if (!navigator.clipboard?.writeText) {
      setCopiedTempPassword(false);
      return;
    }
    try {
      await navigator.clipboard.writeText(createdCredentials.temporaryPassword);
      setCopiedTempPassword(true);
    } catch {
      setCopiedTempPassword(false);
    }
  };

  const handleOpenEditRolesModal = (member: AdminMember) => {
    setEditMemberError(null);
    setEditingMember(member);
    setEditMemberRoles([...member.roles]);
  };

  const handleSaveMemberRoles = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!editingMember || editMemberRoles.length === 0) {
      setEditMemberError('Please select at least one role.');
      return;
    }
    setEditMemberError(null);
    setLoading(true);
    try {
      const updated = await api.updateAdminMemberRoles(editingMember.id, editMemberRoles);
      setMembers(prev => prev.map(m => (m.id === updated.id ? updated : m)));
      setEditingMember(null);
      setCreatedCredentials(null);
      setNotification({
        type: 'success',
        message: `Roles updated for ${updated.fullName}. All active sessions for this member have been revoked.`,
      });
    } catch (err: any) {
      setEditMemberError(err?.message || 'Failed to update member roles');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div style={{ maxWidth: 1400, margin: 'var(--space-2000) auto', padding: '0 var(--space-1500)' }}>
      {/* Notifications */}
      {notification && (
        <div
          className={`notice notice-${notification.type === 'success' ? 'success' : 'error'}`}
          role={notification.type === 'error' ? 'alert' : 'status'}
        >
          <span>{notification.message}</span>
          <button
            type="button"
            onClick={() => setNotification(null)}
            aria-label="Dismiss notification"
            className="icon-btn-hit"
            style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}
          >
            <X size={18} aria-hidden="true" />
          </button>
        </div>
      )}

      {/* Header bar */}
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-1000)', marginBottom: 'var(--space-1500)' }}>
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
          onClick={() => setActiveTab('TICKETS')}
          aria-pressed={activeTab === 'TICKETS'}
          className={`tab-btn${activeTab === 'TICKETS' ? ' is-active' : ''}`}
        >
          <Layers size={16} /> Ticket Queue &amp; Ownership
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

        <button
          type="button"
          onClick={() => setActiveTab('NOTIFICATIONS')}
          aria-pressed={activeTab === 'NOTIFICATIONS'}
          className={`tab-btn${activeTab === 'NOTIFICATIONS' ? ' is-active' : ''}`}
        >
          <Sliders size={16} /> Notification Rules
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('MEMBERS')}
          aria-pressed={activeTab === 'MEMBERS'}
          className={`tab-btn${activeTab === 'MEMBERS' ? ' is-active' : ''}`}
        >
          <Users size={16} /> Members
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
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Seq ID</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Timestamp</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Action</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Entity</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Actor</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>SHA-256 Current Hash</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Previous Hash</th>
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
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', marginBottom: 'var(--space-1250)' }}>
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
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Key</th>
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Value</th>
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Type</th>
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Description</th>
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Last Modified</th>
                  <th scope="col" style={{ padding: 'var(--space-750)' }}>Action</th>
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
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', marginBottom: 'var(--space-1250)' }}>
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
                  <button
                    type="button"
                    onClick={() => handleToggleDepartment(dept)}
                    className={`badge ${dept.isActive ? 'badge-success' : 'badge-secondary'}`}
                    style={{ border: 'none', cursor: 'pointer' }}
                    title="Click to toggle department active status"
                  >
                    {dept.isActive ? 'ACTIVE' : 'INACTIVE'}
                  </button>
                </div>
                <div style={{ fontWeight: 600, fontSize: 'var(--fs-1000)', color: 'var(--text-primary)' }}>{dept.name}</div>
                <div style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)' }}>{dept.description || 'No description provided'}</div>
              </div>
            ))}
          </div>

          {/* Dynamic Routing Rules (P1 §3.5) */}
          <div style={{ marginTop: 'var(--space-1750)', paddingTop: 'var(--space-1250)', borderTop: '1px solid var(--border-subtle)' }}>
            <h3 style={{ fontSize: 'var(--fs-1100)', fontWeight: 700, margin: '0 0 var(--space-750) 0' }}>Dynamic Routing Rules</h3>
            <form onSubmit={handleCreateRoutingRule} style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}>
              <input aria-label="Routing Rule Name" className="input" placeholder="Rule Name" value={ruleName} onChange={(e) => setRuleName(e.target.value)} required />
              <input aria-label="Category Pattern" className="input" placeholder="Category Pattern" value={ruleCategoryPattern} onChange={(e) => setRuleCategoryPattern(e.target.value)} required />
              <input aria-label="Routing Keywords" className="input" placeholder="Keywords (optional)" value={ruleKeywordPattern} onChange={(e) => setRuleKeywordPattern(e.target.value)} />
              <select aria-label="Target Resolver Department" className="input" value={ruleTargetDeptId} onChange={(e) => setRuleTargetDeptId(e.target.value ? Number(e.target.value) : '')} required>
                <option value="">Target Dept...</option>
                {departments.map((d) => (
                  <option key={d.id} value={d.id}>{d.name}</option>
                ))}
              </select>
              <button type="submit" disabled={loading} className="btn btn-primary btn-sm">Add Rule</button>
            </form>
            {routingRules.length > 0 && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-400)' }}>
                {routingRules.map((r) => (
                  <div key={r.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', padding: 'var(--space-600) var(--space-850)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-sm)', border: '1px solid var(--border-subtle)', fontSize: 'var(--fs-812)' }}>
                    <span><b>{r.ruleName}</b> &bull; {r.categoryPattern} {r.keywordPattern ? `(${r.keywordPattern})` : ''} &rarr; <b>{r.targetDepartmentCode}</b></span>
                    <button type="button" onClick={() => handleDeleteRoutingRule(r.id)} className="btn btn-secondary btn-sm">Delete</button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* TAB 4: SLA Policies & Holidays */}
      {activeTab === 'SLA' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1500)' }}>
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
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', marginBottom: 'var(--space-1000)' }}>
                <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0 }}>Company Holidays</h2>
                <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                  {calendars.length > 0 && (
                    <select
                      aria-label="Select business calendar"
                      className="input"
                      style={{ width: 220 }}
                      value={selectedCalendarId || calendars.find(c => c.isDefault)?.id || calendars[0]?.id || ''}
                      onChange={(e) => setSelectedCalendarId(Number(e.target.value))}
                    >
                      {calendars.map(c => (
                        <option key={c.id} value={c.id}>
                          {c.calendarName} ({c.timezone})
                        </option>
                      ))}
                    </select>
                  )}
                  <button
                    onClick={() => setIsAddHolidayModalOpen(true)}
                    className="btn btn-secondary"
                    style={{ fontSize: 'var(--fs-800)', display: 'flex', alignItems: 'center', gap: 'var(--space-300)' }}
                  >
                    <Plus size={14} /> Add Holiday
                  </button>
                </div>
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
                      <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
                        <span style={{ fontSize: 'var(--fs-812)', color: 'var(--primary)', fontWeight: 600 }}>{h.holidayDate}</span>
                        <button type="button" onClick={() => handleDeleteHoliday(h.id)} className="btn btn-secondary btn-sm">Delete</button>
                      </div>
                    </div>
                  ))
                )}
              </div>
              {calendars.length > 0 && (
                <div style={{ marginTop: 'var(--space-1000)', paddingTop: 'var(--space-750)', borderTop: '1px solid var(--border-subtle)', fontSize: 'var(--fs-812)', color: 'var(--text-secondary)' }}>
                  <b>Calendars:</b> {calendars.map(c => `${c.calendarName} (${c.timezone} ${c.workStartTime}-${c.workEndTime})`).join(' | ')}
                </div>
              )}
            </div>
          </div>

          {/* AI SLA Policy Document Panel */}
          <div className="card" style={{ padding: 'var(--space-1500)', display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', flexWrap: 'wrap', gap: 'var(--space-1000)' }}>
              <div>
                <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: 0, display: 'flex', alignItems: 'center', gap: 'var(--space-500)' }}>
                  <FileText size={18} color="var(--primary)" /> AI SLA Policy Document
                </h2>
                <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', margin: 'var(--space-250) 0 0 0' }}>
                  Upload a versioned SLA policy document (.pdf, .docx, .txt, .md). Extracted policy rules are injected directly into AI triage to derive ticket priority (P1–P4).
                </p>
              </div>
              <form
                onSubmit={handleUploadSlaDocument}
                style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', flexWrap: 'wrap' }}
              >
                <input
                  type="file"
                  accept=".pdf,.docx,.txt,.md"
                  aria-label="Upload SLA policy document"
                  className="input"
                  style={{ width: 'auto', padding: 'var(--space-400)' }}
                  onChange={(e) => setSelectedPolicyFile(e.target.files?.[0] || null)}
                />
                <button
                  type="submit"
                  disabled={uploadingPolicyDoc || !selectedPolicyFile}
                  className="btn btn-primary btn-sm"
                  style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-300)', whiteSpace: 'nowrap' }}
                >
                  <Upload size={14} aria-hidden="true" />
                  {uploadingPolicyDoc ? 'Uploading...' : 'Upload Policy Document'}
                </button>
              </form>
            </div>

            {policyDocNotice && (
              <div
                role={policyDocNotice.type === 'error' ? 'alert' : 'status'}
                className={`notice notice-${policyDocNotice.type === 'success' ? 'success' : 'error'}`}
                style={{ marginBottom: 0, display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}
              >
                <span>{policyDocNotice.message}</span>
                <button
                  type="button"
                  onClick={() => setPolicyDocNotice(null)}
                  aria-label="Dismiss policy document notice"
                  className="icon-btn-hit"
                  style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}
                >
                  <X size={16} aria-hidden="true" />
                </button>
              </div>
            )}

            {activePolicyDoc && (
              <div style={{
                padding: 'var(--space-1000)',
                borderRadius: 'var(--radius-md)',
                background: 'var(--bg-primary)',
                border: '1px solid var(--border-subtle)',
                display: 'flex',
                flexDirection: 'column',
                gap: 'var(--space-750)',
              }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)' }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                    <span className="badge badge-success">ACTIVE POLICY</span>
                    <span style={{ fontWeight: 700, color: 'var(--text-primary)' }}>
                      v{activePolicyDoc.versionNumber} &bull; {activePolicyDoc.fileName}
                    </span>
                    <span style={{ fontSize: 'var(--fs-812)', color: 'var(--text-muted)' }}>
                      {activePolicyDoc.extractedCharCount.toLocaleString()} extracted chars
                    </span>
                  </div>
                  <button
                    type="button"
                    onClick={() => setShowPolicyPreview(prev => !prev)}
                    className="btn btn-secondary btn-sm"
                  >
                    {showPolicyPreview ? 'Hide Extracted Text' : 'Preview Extracted Text'}
                  </button>
                </div>
                {showPolicyPreview && (
                  <pre style={{
                    margin: 0,
                    padding: 'var(--space-750)',
                    background: 'var(--bg-card)',
                    borderRadius: 'var(--radius-sm)',
                    border: '1px solid var(--border-subtle)',
                    fontSize: 'var(--fs-800)',
                    whiteSpace: 'pre-wrap',
                    maxHeight: 240,
                    overflowY: 'auto',
                    color: 'var(--text-secondary)',
                  }}>
                    {activePolicyDoc.extractedTextPreview}
                  </pre>
                )}
              </div>
            )}

            <div className="table-scroll" style={{ overflowX: 'auto' }}>
              <table
                className="data-table"
                style={{ width: '100%', borderCollapse: 'collapse', textAlign: 'left', fontSize: 'var(--fs-850)' }}
              >
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Version</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>File Name</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Uploaded By</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Uploaded At</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Status</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {slaPolicyDocuments.length === 0 ? (
                    <tr>
                      <td colSpan={6} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 'var(--space-1250)' }}>
                        No SLA policy document uploaded yet. AI triage is currently using the general priority rules.
                      </td>
                    </tr>
                  ) : (
                    slaPolicyDocuments.map(doc => (
                      <tr key={doc.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', fontWeight: 700, color: 'var(--primary)', whiteSpace: 'nowrap' }}>
                          v{doc.versionNumber}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-primary)', whiteSpace: 'nowrap' }}>
                          {doc.fileName}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-secondary)', whiteSpace: 'nowrap' }}>
                          {doc.uploadedBy}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-muted)', whiteSpace: 'nowrap' }}>
                          {new Date(doc.uploadedAt).toLocaleString()}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          <span className={`badge ${doc.active ? 'badge-success' : 'badge-secondary'}`}>
                            {doc.active ? 'ACTIVE' : 'ARCHIVED'}
                          </span>
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          <div style={{ display: 'flex', gap: '8px', alignItems: 'center' }}>
                            {!doc.active && (
                              <button
                                type="button"
                                onClick={() => handleActivateSlaDocument(doc)}
                                disabled={loading}
                                className="btn btn-primary btn-sm"
                              >
                                Set Active
                              </button>
                            )}
                            <button
                              type="button"
                              onClick={() => handleDownloadSlaDocument(doc)}
                              className="btn btn-secondary btn-sm"
                              style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-250)' }}
                            >
                              <Download size={13} aria-hidden="true" /> Download
                            </button>
                          </div>
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {/* TAB 5: Dead-Letter Queue (DLQ) */}
      {activeTab === 'DLQ' && (
        <div className="card" style={{ padding: 'var(--space-1500)' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', marginBottom: 'var(--space-1250)' }}>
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
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Ticket</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>System</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Operation</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Attempts</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Error Reason</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Status</th>
                    <th scope="col" style={{ padding: 'var(--space-750)' }}>Action</th>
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

          {deadLetterJobs.length > 0 && (
            <div style={{ marginTop: 'var(--space-1500)', paddingTop: 'var(--space-1250)', borderTop: '1px solid var(--border-subtle)' }}>
              <h3 style={{ fontSize: 'var(--fs-1100)', fontWeight: 700, margin: '0 0 var(--space-750) 0' }}>Queue Backup Dead-Letter Jobs</h3>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)' }}>
                {deadLetterJobs.map((job) => (
                  <div key={job.jobId} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', padding: 'var(--space-600) var(--space-850)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-sm)', border: '1px solid var(--border-subtle)', fontSize: 'var(--fs-812)' }}>
                    <div>
                      <b>{job.jobId}</b> ({job.queueName}) &bull; retries {job.retryCount}/{job.maxRetries}
                      {job.errorMessage && <div style={{ color: 'var(--danger-text)' }}>{job.errorMessage}</div>}
                    </div>
                    <button type="button" onClick={() => handleReplayQueueJob(job.jobId)} className="btn btn-secondary btn-sm">
                      Replay Job
                    </button>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>
      )}

      {/* TAB 6: Notification Rules */}
      {activeTab === 'NOTIFICATIONS' && (
        <div className="card" style={{ padding: 'var(--space-1500)' }}>
          <h2 style={{ fontSize: 'var(--fs-1250)', fontWeight: 700, margin: '0 0 var(--space-1000) 0' }}>Notification Delivery Rules</h2>
          <form onSubmit={handleCreateNotificationRule} style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(160px, 1fr))', gap: 'var(--space-500)', marginBottom: 'var(--space-1250)' }}>
            <input aria-label="Notification Rule Name" className="input" placeholder="Rule Name" value={notifRuleName} onChange={(e) => setNotifRuleName(e.target.value)} required />
            <input aria-label="Notification Event Type" className="input" placeholder="Event Type (e.g. SLA_BREACH)" value={notifEventType} onChange={(e) => setNotifEventType(e.target.value)} required />
            <select aria-label="Notification Channel" className="input" value={notifChannel} onChange={(e) => setNotifChannel(e.target.value)}>
              <option value="EMAIL">EMAIL</option>
              <option value="WEBHOOK">WEBHOOK</option>
            </select>
            <input aria-label="Notification Recipient Specification" className="input" placeholder="Recipient (REQUESTER / ASSIGNEE / ADMINS / email / URL)" value={notifRecipientSpec} onChange={(e) => setNotifRecipientSpec(e.target.value)} required />
            <button type="submit" disabled={loading} className="btn btn-primary btn-sm">Add Rule</button>
          </form>
          {notificationRules.length === 0 ? (
            <div style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-850)' }}>Using built-in requester/assignee default notification routing.</div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)' }}>
              {notificationRules.map((r) => (
                <div key={r.id} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)', padding: 'var(--space-750) var(--space-1000)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-sm)', border: '1px solid var(--border-subtle)', fontSize: 'var(--fs-850)' }}>
                  <div>
                    <b>{r.ruleName}</b> &bull; <span className="badge badge-info">{r.channel}</span> &bull; {r.eventType} &rarr; <code>{r.recipientSpec}</code>
                  </div>
                  <button type="button" onClick={() => handleDeleteNotificationRule(r.id)} className="btn btn-secondary btn-sm">Delete</button>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Edit Config Modal */}
      <ModalDialog
        isOpen={Boolean(editingConfig)}
        onClose={() => setEditingConfig(null)}
        title={editingConfig ? `Update Parameter: ${editingConfig.configKey}` : 'Update Parameter'}
        maxWidth="520px"
      >
        {editingConfig && (
          <div>
            <p style={{ fontSize: 'var(--fs-812)', color: 'var(--text-secondary)', marginBottom: 'var(--space-1250)' }}>
              Updates apply instantly, invalidate Redis cache, and append to the cryptographic audit trail.
            </p>

            <form onSubmit={handleSaveConfig} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
              <div>
                <label htmlFor="adminconsole-field-1" className="form-label">Configuration Value ({editingConfig.valueType}) *</label>
                {editingConfig.configKey === 'ai.triage.provider' ? (
                  <select
                    id="adminconsole-field-1"
                    aria-label="AI Triage Provider"
                    className="input"
                    value={newConfigValue}
                    onChange={(e) => setNewConfigValue(e.target.value)}
                  >
                    <option value="CLAUDE">CLAUDE</option>
                    <option value="GEMINI">GEMINI</option>
                  </select>
                ) : (
                  <input id="adminconsole-field-1"
                    type="text"
                    className="input"
                    value={newConfigValue}
                    onChange={(e) => setNewConfigValue(e.target.value)}
                    required
                  />
                )}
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

              <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', marginTop: 'var(--space-500)', flexWrap: 'wrap' }}>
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
        )}
      </ModalDialog>

      {/* Add Department Modal */}
      <ModalDialog
        isOpen={isAddDeptModalOpen}
        onClose={() => setIsAddDeptModalOpen(false)}
        title="Register Resolver Department"
        maxWidth="480px"
      >
        <form onSubmit={handleCreateDept} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)', marginTop: 'var(--space-500)' }}>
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
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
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
      </ModalDialog>

      {/* Add Holiday Modal */}
      <ModalDialog
        isOpen={isAddHolidayModalOpen}
        onClose={() => setIsAddHolidayModalOpen(false)}
        title="Add Company Holiday"
        maxWidth="450px"
      >
        <form onSubmit={handleAddHoliday} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)', marginTop: 'var(--space-500)' }}>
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
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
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
      </ModalDialog>

      {/* TAB: Ticket Queue & Ownership */}
      {activeTab === 'TICKETS' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1500)' }}>
          <div className="card" style={{ padding: 'var(--space-1250)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-1000)' }}>
            <div>
              <h2 style={{ margin: 0, fontSize: 'var(--fs-1125)', fontWeight: 700 }}>Global Ticket Queue &amp; Ownership</h2>
              <p style={{ margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-850)', color: 'var(--text-secondary)' }}>
                Inspect cross-department tickets and explicitly accept ownership to initiate investigation.
              </p>
            </div>
            <div style={{ display: 'flex', gap: 'var(--space-600)', flexWrap: 'wrap', alignItems: 'center' }}>
              <select
                aria-label="Filter tickets by status"
                className="input"
                style={{ width: 200 }}
                value={ticketStatusFilter}
                onChange={(e) => setTicketStatusFilter(e.target.value)}
              >
                <option value="ALL">All Statuses</option>
                <option value="ASSIGNMENT_PENDING">Assignment Pending</option>
                <option value="ASSIGNED">Assigned</option>
                <option value="REOPENED">Reopened</option>
                <option value="IN_PROGRESS">In Progress</option>
                <option value="PENDING_REQUESTER">Pending Requester</option>
                <option value="MANUAL_TRIAGE">Manual Triage</option>
                <option value="RESOLVED">Resolved</option>
                <option value="CLOSED">Closed</option>
              </select>
              <input
                type="text"
                aria-label="Filter tickets by keyword"
                className="input"
                style={{ width: 240 }}
                placeholder="Search ticket # or title..."
                value={ticketKeywordFilter}
                onChange={(e) => setTicketKeywordFilter(e.target.value)}
              />
            </div>
          </div>

          <div className="card" style={{ padding: 'var(--space-1500)' }}>
            <div className="table-scroll" style={{ overflowX: 'auto' }}>
              <table
                className="data-table"
                style={{ width: '100%', borderCollapse: 'collapse', textAlign: 'left', fontSize: 'var(--fs-850)' }}
              >
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Ticket #</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Title</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Dept / Team</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Priority</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Status</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Ownership</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {adminTickets.length === 0 ? (
                    <tr>
                      <td colSpan={7} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 'var(--space-1500)' }}>
                        No tickets match the current filters.
                      </td>
                    </tr>
                  ) : (
                    adminTickets.map(ticket => {
                      const ownedByYou = isTicketOwnedByAdmin(ticket);
                      const acceptable = isTicketAcceptableForAdmin(ticket);
                      return (
                        <tr key={ticket.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', fontWeight: 700, color: 'var(--primary)', whiteSpace: 'nowrap' }}>
                            {ticket.ticketNumber}
                          </td>
                          <td
                            title={ticket.title}
                            style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', minWidth: 200, maxWidth: 320, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}
                          >
                            {ticket.title}
                          </td>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-secondary)', whiteSpace: 'nowrap' }}>
                            {ticket.assignedTeam || '-'}
                          </td>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                            <span className={`badge badge-${ticket.priority?.toLowerCase() || 'p3'}`}>{ticket.priority || 'P3'}</span>
                          </td>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                            <span className="badge badge-secondary">{ticket.status}</span>
                          </td>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                            {ownedByYou ? (
                              <span className="badge badge-success">Owned by You</span>
                            ) : ticket.assignedUserName ? (
                              <span className="badge badge-info">Assigned: {ticket.assignedUserName}</span>
                            ) : (
                              <span className="badge badge-warning">Unassigned</span>
                            )}
                          </td>
                          <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                            <div style={{ display: 'flex', gap: '8px', alignItems: 'center', flexWrap: 'nowrap' }}>
                              {acceptable && (
                                <button
                                  type="button"
                                  onClick={() => handleAdminAcceptTicket(ticket)}
                                  disabled={acceptingTicketId === ticket.id}
                                  className="btn btn-primary btn-sm"
                                  style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-250)' }}
                                >
                                  <UserCheck size={13} aria-hidden="true" /> Accept Ticket
                                </button>
                              )}
                              <button
                                type="button"
                                onClick={() => handleOpenAdminTicketModal(ticket)}
                                className="btn btn-secondary btn-sm"
                                style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-250)' }}
                              >
                                <Eye size={13} aria-hidden="true" /> View / Manage
                              </button>
                            </div>
                          </td>
                        </tr>
                      );
                    })
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {/* TAB: Members Management */}
      {activeTab === 'MEMBERS' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1500)' }}>
          {createdCredentials && (
            <div
              role="status"
              className="notice notice-success"
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                flexWrap: 'wrap',
                gap: 'var(--space-750)',
              }}
            >
              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-250)' }}>
                <div style={{ fontWeight: 700 }}>
                  Member created: {createdCredentials.fullName} ({createdCredentials.email})
                </div>
                <div style={{ fontSize: 'var(--fs-850)', display: 'flex', alignItems: 'center', gap: 'var(--space-500)', flexWrap: 'wrap' }}>
                  <span>One-time temporary password:</span>
                  <code style={{
                    background: 'var(--bg-card)',
                    color: 'var(--text-primary)',
                    padding: 'var(--space-200) var(--space-500)',
                    borderRadius: 'var(--radius-sm)',
                    border: '1px solid var(--success-border)',
                    fontWeight: 700,
                    letterSpacing: '0.03em',
                  }}>
                    {createdCredentials.temporaryPassword}
                  </code>
                  <button
                    type="button"
                    onClick={handleCopyTempPassword}
                    className="btn btn-secondary btn-sm"
                    style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-250)' }}
                  >
                    {copiedTempPassword ? <Check size={13} aria-hidden="true" /> : <Copy size={13} aria-hidden="true" />}
                    {copiedTempPassword ? 'Copied' : 'Copy'}
                  </button>
                </div>
              </div>
              <button
                type="button"
                onClick={() => setCreatedCredentials(null)}
                aria-label="Dismiss temporary password notice"
                className="icon-btn-hit"
                style={{ background: 'none', border: 'none', color: 'inherit', cursor: 'pointer' }}
              >
                <X size={18} aria-hidden="true" />
              </button>
            </div>
          )}

          <div className="card" style={{ padding: 'var(--space-1250)', display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-1000)' }}>
            <div>
              <h2 style={{ margin: 0, fontSize: 'var(--fs-1125)', fontWeight: 700 }}>Organization Members &amp; Access Roles</h2>
              <p style={{ margin: 'var(--space-250) 0 0 0', fontSize: 'var(--fs-850)', color: 'var(--text-secondary)' }}>
                Onboard team members with temporary credentials and manage RBAC role assignments. Role updates immediately revoke active sessions.
              </p>
            </div>
            <div style={{ display: 'flex', gap: 'var(--space-600)', flexWrap: 'wrap', alignItems: 'center' }}>
              <input
                type="text"
                aria-label="Search members by name or email"
                className="input"
                style={{ width: 260 }}
                placeholder="Search by name, email, or ID..."
                value={memberKeyword}
                onChange={(e) => setMemberKeyword(e.target.value)}
              />
              <button
                type="button"
                onClick={handleOpenAddMemberModal}
                className="btn btn-primary"
                style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-400)', whiteSpace: 'nowrap' }}
              >
                <UserPlus size={16} aria-hidden="true" /> Add Member
              </button>
            </div>
          </div>

          <div className="card" style={{ padding: 'var(--space-1500)' }}>
            <div className="table-scroll" style={{ overflowX: 'auto' }}>
              <table
                className="data-table"
                style={{ width: '100%', borderCollapse: 'collapse', textAlign: 'left', fontSize: 'var(--fs-850)' }}
              >
                <thead>
                  <tr style={{ borderBottom: '1px solid var(--border-subtle)', textAlign: 'left', color: 'var(--text-muted)' }}>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Name</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Email</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Department</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Roles</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Status</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Jira</th>
                    <th scope="col" style={{ padding: '0.75rem 1rem', textAlign: 'left', whiteSpace: 'nowrap', fontWeight: 600 }}>Actions</th>
                  </tr>
                </thead>
                <tbody>
                  {members.length === 0 ? (
                    <tr>
                      <td colSpan={7} style={{ textAlign: 'center', color: 'var(--text-muted)', padding: 'var(--space-1500)' }}>
                        No members match the current search.
                      </td>
                    </tr>
                  ) : (
                    members.map(member => (
                      <tr key={member.id} style={{ borderBottom: '1px solid var(--border-subtle)' }}>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          <div style={{ fontWeight: 600, color: 'var(--text-primary)' }}>{member.fullName}</div>
                          <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)' }}>{member.employeeId}</div>
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-secondary)', whiteSpace: 'nowrap' }}>
                          {member.email}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', color: 'var(--text-secondary)', whiteSpace: 'nowrap' }}>
                          {member.department}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle' }}>
                          <div style={{ display: 'flex', gap: 'var(--space-300)', flexWrap: 'wrap' }}>
                            {member.roles.map(role => (
                              <span
                                key={role}
                                className={`badge ${role === 'ROLE_ADMINISTRATOR' ? 'badge-primary' : 'badge-secondary'}`}
                              >
                                {ROLE_LABELS[role] || role}
                              </span>
                            ))}
                          </div>
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          {member.locked ? (
                            <span className="badge badge-danger">Locked</span>
                          ) : member.active ? (
                            <span className="badge badge-success">Active</span>
                          ) : (
                            <span className="badge badge-warning">Inactive</span>
                          )}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          {member.jiraConnected ? (
                            <div title={member.jiraEmail || 'Jira Connected'}>
                              <span className="badge badge-success">Connected</span>
                              {member.jiraEmail && (
                                <div style={{ fontSize: 'var(--fs-750)', color: 'var(--text-muted)', marginTop: '2px' }}>
                                  {member.jiraEmail}
                                </div>
                              )}
                            </div>
                          ) : (
                            <span className="badge badge-neutral">Not Linked</span>
                          )}
                        </td>
                        <td style={{ padding: '0.75rem 1rem', verticalAlign: 'middle', whiteSpace: 'nowrap' }}>
                          <button
                            type="button"
                            onClick={() => handleOpenEditRolesModal(member)}
                            className="btn btn-secondary btn-sm"
                            style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-250)' }}
                          >
                            <Edit2 size={13} aria-hidden="true" /> Edit Roles
                          </button>
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      )}

      {/* Add Member Modal */}
      <ModalDialog
        isOpen={isAddMemberModalOpen}
        onClose={() => setIsAddMemberModalOpen(false)}
        title="Add Organization Member"
        maxWidth="520px"
      >
        <form onSubmit={handleCreateMember} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
          {addMemberError && (
            <div role="alert" className="notice notice-error" style={{ marginBottom: 0 }}>
              <span>{addMemberError}</span>
            </div>
          )}

          <div>
            <label htmlFor="admin-member-name" className="form-label">Full Name *</label>
            <input
              id="admin-member-name"
              type="text"
              className="input"
              placeholder="e.g. Jordan Taylor"
              value={newMemberName}
              onChange={(e) => setNewMemberName(e.target.value)}
              required
            />
          </div>

          <div>
            <label htmlFor="admin-member-email" className="form-label">Email Address *</label>
            <input
              id="admin-member-email"
              type="email"
              className="input"
              placeholder="e.g. jordan.taylor@dos.local"
              value={newMemberEmail}
              onChange={(e) => setNewMemberEmail(e.target.value)}
              required
            />
          </div>

          <div>
            <label htmlFor="admin-member-department" className="form-label">Department (optional)</label>
            <select
              id="admin-member-department"
              className="input"
              value={newMemberDepartment}
              onChange={(e) => setNewMemberDepartment(e.target.value)}
            >
              <option value="">General (Default)</option>
              {departments
                .filter(d => d.isActive)
                .map(d => (
                  <option key={d.id} value={d.name}>
                    {d.name}
                  </option>
                ))}
            </select>
          </div>

          <fieldset style={{ border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-md)', padding: 'var(--space-750)' }}>
            <legend style={{ fontWeight: 600, fontSize: 'var(--fs-850)', padding: '0 var(--space-300)' }}>
              Assigned Roles *
            </legend>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 'var(--space-500)' }}>
              {AVAILABLE_ROLES.map(r => (
                <label
                  key={r.value}
                  style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', cursor: 'pointer', fontSize: 'var(--fs-875)' }}
                >
                  <input
                    type="checkbox"
                    checked={newMemberRoles.includes(r.value)}
                    onChange={() => setNewMemberRoles(prev => toggleRoleInList(prev, r.value))}
                  />
                  <span>{r.label}</span>
                </label>
              ))}
            </div>
          </fieldset>

          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
            <button
              type="button"
              onClick={() => setIsAddMemberModalOpen(false)}
              className="btn btn-secondary"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={loading || newMemberRoles.length === 0}
              className="btn btn-primary"
            >
              Create Member
            </button>
          </div>
        </form>
      </ModalDialog>

      {/* Edit Member Roles Modal */}
      <ModalDialog
        isOpen={Boolean(editingMember)}
        onClose={() => setEditingMember(null)}
        title="Edit Member Roles"
        maxWidth="500px"
      >
        {editingMember && (
          <form onSubmit={handleSaveMemberRoles} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1000)' }}>
            {editMemberError && (
              <div role="alert" className="notice notice-error" style={{ marginBottom: 0 }}>
                <span>{editMemberError}</span>
              </div>
            )}

            <div style={{ padding: 'var(--space-750)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)', fontSize: 'var(--fs-875)' }}>
              <div style={{ fontWeight: 700, color: 'var(--text-primary)' }}>{editingMember.fullName}</div>
              <div style={{ color: 'var(--text-secondary)', fontSize: 'var(--fs-812)' }}>{editingMember.email}</div>
            </div>

            <fieldset style={{ border: '1px solid var(--border-subtle)', borderRadius: 'var(--radius-md)', padding: 'var(--space-750)' }}>
              <legend style={{ fontWeight: 600, fontSize: 'var(--fs-850)', padding: '0 var(--space-300)' }}>
                Roles
              </legend>
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(170px, 1fr))', gap: 'var(--space-500)' }}>
                {AVAILABLE_ROLES.map(r => {
                  const isSelfAdminGuard = editingMember.id === user?.id && r.value === 'ROLE_ADMINISTRATOR';
                  return (
                    <label
                      key={r.value}
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        gap: 'var(--space-400)',
                        cursor: isSelfAdminGuard ? 'not-allowed' : 'pointer',
                        fontSize: 'var(--fs-875)',
                      }}
                    >
                      <input
                        type="checkbox"
                        checked={isSelfAdminGuard ? true : editMemberRoles.includes(r.value)}
                        disabled={isSelfAdminGuard}
                        onChange={() => setEditMemberRoles(prev => toggleRoleInList(prev, r.value))}
                      />
                      <span>{r.label}</span>
                    </label>
                  );
                })}
              </div>
            </fieldset>

            {editingMember.id === user?.id && (
              <p style={{ margin: 0, fontSize: 'var(--fs-812)', color: 'var(--text-muted)' }}>
                Your own Administrator role is locked to prevent self-lockout.
              </p>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 'var(--space-750)', flexWrap: 'wrap' }}>
              <button
                type="button"
                onClick={() => setEditingMember(null)}
                className="btn btn-secondary"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={loading || editMemberRoles.length === 0}
                className="btn btn-primary"
              >
                Save Roles
              </button>
            </div>
          </form>
        )}
      </ModalDialog>

      {/* Ticket Detail & Ownership Modal */}
      <ModalDialog
        isOpen={Boolean(selectedAdminTicket)}
        onClose={() => setSelectedAdminTicket(null)}
        title={selectedAdminTicket ? `${selectedAdminTicket.ticketNumber} — ${selectedAdminTicket.title}` : 'Ticket Details'}
        maxWidth="780px"
      >
        {selectedAdminTicket && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-1250)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-600)' }}>
              <div style={{ display: 'flex', gap: 'var(--space-400)', flexWrap: 'wrap', alignItems: 'center' }}>
                <span className="badge badge-info">{selectedAdminTicket.submissionType}</span>
                <span className={`badge badge-${selectedAdminTicket.priority?.toLowerCase() || 'p3'}`}>{selectedAdminTicket.priority}</span>
                <span className="badge badge-secondary">{selectedAdminTicket.status}</span>
                {isTicketOwnedByAdmin(selectedAdminTicket) ? (
                  <span className="badge badge-success">Owned by You</span>
                ) : selectedAdminTicket.assignedUserName ? (
                  <span className="badge badge-info">Assigned: {selectedAdminTicket.assignedUserName}</span>
                ) : (
                  <span className="badge badge-warning">Unassigned</span>
                )}
              </div>
              {isTicketAcceptableForAdmin(selectedAdminTicket) && (
                <button
                  type="button"
                  onClick={() => handleAdminAcceptTicket(selectedAdminTicket)}
                  disabled={acceptingTicketId === selectedAdminTicket.id}
                  className="btn btn-primary btn-sm"
                  style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-300)' }}
                >
                  <UserCheck size={14} aria-hidden="true" /> Accept Ticket
                </button>
              )}
            </div>

            <div style={{ fontSize: 'var(--fs-875)', color: 'var(--text-secondary)', whiteSpace: 'pre-wrap', lineHeight: 1.5 }}>
              {selectedAdminTicket.description}
            </div>

            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(180px, 1fr))', gap: 'var(--space-600)', padding: 'var(--space-750)', background: 'var(--bg-primary)', borderRadius: 'var(--radius-md)', border: '1px solid var(--border-subtle)', fontSize: 'var(--fs-812)' }}>
              <div><div style={{ color: 'var(--text-muted)' }}>Department / Team</div><b>{selectedAdminTicket.assignedTeam || 'Unassigned'}</b></div>
              <div><div style={{ color: 'var(--text-muted)' }}>Category</div><b>{selectedAdminTicket.category || '-'}</b></div>
              <div><div style={{ color: 'var(--text-muted)' }}>Requester</div><b>{selectedAdminTicket.requesterName}</b></div>
              <div><div style={{ color: 'var(--text-muted)' }}>First Response</div><b>{selectedAdminTicket.firstRespondedAt ? new Date(selectedAdminTicket.firstRespondedAt).toLocaleString() : 'Pending'}</b></div>
            </div>

            <TicketAttachmentsView attachments={selectedAdminTicket.attachments} ticketNumber={selectedAdminTicket.ticketNumber} />

            <div style={{ borderTop: '1px solid var(--border-subtle)', paddingTop: 'var(--space-1000)' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-400)', marginBottom: 'var(--space-600)', fontWeight: 700, fontSize: 'var(--fs-900)' }}>
                <MessageSquare size={16} color="var(--primary)" /> Comments &amp; Internal Notes
              </div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)', maxHeight: 180, overflowY: 'auto', marginBottom: 'var(--space-750)' }}>
                {selectedAdminTicket.comments && selectedAdminTicket.comments.length > 0 ? (
                  selectedAdminTicket.comments.map(c => (
                    <div
                      key={c.id}
                      style={{
                        padding: 'var(--space-600) var(--space-750)',
                        borderRadius: 'var(--radius-md)',
                        background: c.isInternal ? 'var(--warning-bg)' : 'var(--bg-primary)',
                        border: `1px solid ${c.isInternal ? 'var(--warning-border)' : 'var(--border-subtle)'}`,
                        fontSize: 'var(--fs-812)',
                      }}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 'var(--space-200)', fontWeight: 600 }}>
                        <span>{c.authorName} {c.isInternal && <span style={{ color: 'var(--warning-strong)' }}><Lock size={10} /> Internal</span>}</span>
                        <span style={{ color: 'var(--text-muted)', fontWeight: 400 }}>{new Date(c.createdAt).toLocaleString()}</span>
                      </div>
                      <div>{c.commentText}</div>
                    </div>
                  ))
                ) : (
                  <div style={{ color: 'var(--text-muted)', fontSize: 'var(--fs-812)' }}>No comments recorded yet.</div>
                )}
              </div>
              <form onSubmit={handleAdminAddComment} style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-500)' }}>
                <textarea
                  aria-label="Add admin comment"
                  className="input"
                  rows={2}
                  placeholder="Add an operational update or internal note..."
                  value={adminCommentText}
                  onChange={(e) => setAdminCommentText(e.target.value)}
                />
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 'var(--space-500)' }}>
                  <label style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-350)', fontSize: 'var(--fs-812)', cursor: 'pointer' }}>
                    <input
                      type="checkbox"
                      checked={adminInternalComment}
                      onChange={(e) => setAdminInternalComment(e.target.checked)}
                    />
                    Internal note (hidden from requester)
                  </label>
                  <button type="submit" disabled={loading || !adminCommentText.trim()} className="btn btn-primary btn-sm" style={{ display: 'inline-flex', alignItems: 'center', gap: 'var(--space-300)' }}>
                    <Send size={13} aria-hidden="true" /> Post Comment
                  </button>
                </div>
              </form>
            </div>

            <TicketHistoryView ticketId={selectedAdminTicket.id} refreshTrigger={adminHistoryRefreshTrigger} />
          </div>
        )}
      </ModalDialog>
    </div>
  );
};



