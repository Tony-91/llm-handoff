import React, { useState, useEffect, useCallback, useRef } from 'react';
import './App.css';
import AuthModal from './components/AuthModal';

const API_BASE = '/api/v1';

const HANDOFF_STEPS = [
  { title: 'GitHub Integration & Sync' },
  { title: 'Auto-Generate Manifest' },
  { title: 'Review & Handoff' }
];

function App() {
  const [token, setToken] = useState(() => localStorage.getItem('auth_token') || '');
  const [refreshToken, setRefreshToken] = useState(() => localStorage.getItem('auth_refresh_token') || '');
  const [user, setUser] = useState(() => {
    const saved = localStorage.getItem('auth_user');
    return saved ? JSON.parse(saved) : null;
  });
  const [isAuthModalOpen, setIsAuthModalOpen] = useState(false);

  const [theme, setTheme] = useState(() => {
    const saved = localStorage.getItem('theme');
    if (saved) return saved;
    return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
  });

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
    localStorage.setItem('theme', theme);
    const favicon = document.querySelector('link[rel="icon"]');
    if (favicon) favicon.href = `/branding/icon-${theme}mode.png`;
  }, [theme]);

  const toggleTheme = () => setTheme(t => (t === 'dark' ? 'light' : 'dark'));

  const [projects, setProjects] = useState([]);
  const [formData, setFormData] = useState({ name: '', description: '' });
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  // Expandable cards state: map of projectId -> { ... }
  const [projectState, setProjectState] = useState({});

  // Single in-flight refresh shared by concurrent 401s — refresh tokens rotate,
  // so parallel refresh calls would look like token reuse and revoke the session.
  const refreshPromiseRef = useRef(null);

  const refreshTokens = useCallback(async () => {
    const storedRefreshToken = localStorage.getItem('auth_refresh_token');
    if (!storedRefreshToken) return null;

    if (!refreshPromiseRef.current) {
      refreshPromiseRef.current = fetch(`${API_BASE}/auth/refresh`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: storedRefreshToken })
      })
        .then(async (res) => {
          if (!res.ok) return null;
          const data = await res.json();
          localStorage.setItem('auth_token', data.token);
          localStorage.setItem('auth_refresh_token', data.refreshToken);
          if (data.user) {
            setUser(data.user);
            localStorage.setItem('auth_user', JSON.stringify(data.user));
          }
          setToken(data.token);
          setRefreshToken(data.refreshToken);
          return data;
        })
        .catch(() => null)
        .finally(() => { refreshPromiseRef.current = null; });
    }
    return refreshPromiseRef.current;
  }, []);

  // Helper authenticated fetch: on 401, refresh the access token once and retry
  const authFetch = useCallback(
    async (url, options = {}) => {
      const doFetch = (authToken) => {
        const headers = { ...(options.headers || {}) };
        if (authToken) {
          headers['Authorization'] = `Bearer ${authToken}`;
        }
        return fetch(url, { ...options, headers });
      };

      let res = await doFetch(token);

      if (res.status === 401 && refreshToken) {
        const refreshed = await refreshTokens();
        if (refreshed) {
          res = await doFetch(refreshed.token);
        }
      }

      if (res.status === 401) {
        // Token expired or invalid and refresh failed
        handleLogout();
        setIsAuthModalOpen(true);
      }

      return res;
    },
    [token, refreshToken, refreshTokens]
  );

  const fetchCurrentUser = useCallback(async (authToken) => {
    try {
      const res = await fetch(`${API_BASE}/auth/me`, {
        headers: { Authorization: `Bearer ${authToken}` }
      });
      if (res.ok) {
        const userData = await res.json();
        setUser(userData);
        localStorage.setItem('auth_user', JSON.stringify(userData));
      } else {
        handleLogout();
      }
    } catch (e) {
      console.error('Failed to fetch user profile:', e);
    }
  }, []);

  // Parse token from URL after OAuth2 redirect
  useEffect(() => {
    const urlParams = new URLSearchParams(window.location.search);
    const tokenFromUrl = urlParams.get('token');
    const refreshTokenFromUrl = urlParams.get('refreshToken');

    if (tokenFromUrl) {
      localStorage.setItem('auth_token', tokenFromUrl);
      setToken(tokenFromUrl);
      if (refreshTokenFromUrl) {
        localStorage.setItem('auth_refresh_token', refreshTokenFromUrl);
        setRefreshToken(refreshTokenFromUrl);
      }
      fetchCurrentUser(tokenFromUrl);

      // Clean up token from browser URL
      const cleanUrl = window.location.pathname;
      window.history.replaceState({}, document.title, cleanUrl);
    } else if (token && !user) {
      fetchCurrentUser(token);
    }
  }, [fetchCurrentUser, token, user]);

  const handleAuthSuccess = (newToken, newRefreshToken, newUser) => {
    setToken(newToken);
    setRefreshToken(newRefreshToken || '');
    setUser(newUser);
    localStorage.setItem('auth_token', newToken);
    if (newRefreshToken) {
      localStorage.setItem('auth_refresh_token', newRefreshToken);
    }
    localStorage.setItem('auth_user', JSON.stringify(newUser));
  };

  const handleLogout = () => {
    const storedRefreshToken = localStorage.getItem('auth_refresh_token');
    if (storedRefreshToken) {
      // Revoke the refresh token server-side; fire-and-forget so logout never blocks.
      fetch(`${API_BASE}/auth/logout`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken: storedRefreshToken })
      }).catch(() => {});
    }
    setToken('');
    setRefreshToken('');
    setUser(null);
    setProjects([]);
    setProjectState({});
    localStorage.removeItem('auth_token');
    localStorage.removeItem('auth_refresh_token');
    localStorage.removeItem('auth_user');
  };

  const fetchProjectManifest = useCallback(
    async (projectId, setSpinner = true) => {
      if (setSpinner) {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], loadingManifest: true, errorMessage: null }
        }));
      }

      try {
        const response = await authFetch(`${API_BASE}/projects/${projectId}/manifest`);
        if (response.ok) {
          const data = await response.json();
          setProjectState((prev) => ({
            ...prev,
            [projectId]: {
              ...prev[projectId],
              manifest: data,
              rawInput: prev[projectId]?.rawInput || data.rawContent || JSON.stringify(data.parsedData, null, 2),
              isJsonValid: true,
              loadingManifest: false
            }
          }));
        } else if (response.status === 404) {
          setProjectState((prev) => ({
            ...prev,
            [projectId]: {
              ...prev[projectId],
              manifest: null,
              rawInput: prev[projectId]?.rawInput || '',
              isJsonValid: prev[projectId]?.isJsonValid || false,
              loadingManifest: false
            }
          }));
        } else {
          setProjectState((prev) => ({
            ...prev,
            [projectId]: {
              ...prev[projectId],
              loadingManifest: false,
              errorMessage: 'Failed to load manifest.'
            }
          }));
        }
      } catch (err) {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: {
            ...prev[projectId],
            loadingManifest: false,
            errorMessage: err.message
          }
        }));
      }
    },
    [authFetch]
  );

  const fetchProjects = useCallback(
    async (silent = false) => {
      if (!token) return;
      try {
        setLoading(true);
        const response = await authFetch(`${API_BASE}/projects`);
        if (!response.ok) throw new Error('Failed to fetch projects');
        const data = await response.json();
        setProjects(data);
        setError(null);

        data.forEach((p) => {
          fetchProjectManifest(p.id, false);
        });
      } catch (err) {
        if (!silent) {
          setError(err.message);
        } else {
          console.warn('Initial project fetch failed:', err.message);
        }
      } finally {
        setLoading(false);
      }
    },
    [token, authFetch, fetchProjectManifest]
  );

  useEffect(() => {
    if (token) {
      fetchProjects(true);
    }
  }, [token, fetchProjects]);

  const handleCreateProject = async (e) => {
    e.preventDefault();
    try {
      setLoading(true);
      const response = await authFetch(`${API_BASE}/projects`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(formData)
      });
      if (!response.ok) {
        const errorData = await response.json();
        throw new Error(errorData.message || 'Failed to create project');
      }
      await fetchProjects();
      setFormData({ name: '', description: '' });
      setError(null);
    } catch (err) {
      setError(err.message);
    } finally {
      setLoading(false);
    }
  };

  const toggleExpandProject = async (projectId) => {
    const current = projectState[projectId] || {};
    const willExpand = !current.expanded;

    setProjectState((prev) => ({
      ...prev,
      [projectId]: {
        ...prev[projectId],
        expanded: willExpand
      }
    }));

    if (willExpand && !current.manifest) {
      await fetchProjectManifest(projectId);
    }
  };

  const goToStep = (projectId, step) => {
    setTimeout(() => {
      const el = document.getElementById(`steps-carousel-${projectId}`);
      if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }, 0);
    setProjectState((prev) => {
      const current = prev[projectId]?.activeStep || 0;
      const next = Math.max(0, Math.min(HANDOFF_STEPS.length - 1, step));
      return {
        ...prev,
        [projectId]: {
          ...prev[projectId],
          activeStep: next,
          stepDirection: next >= current ? 'forward' : 'back'
        }
      };
    });
  };

  const validateJson = (text) => {
    if (!text || !text.trim()) return false;
    try {
      const parsed = JSON.parse(text);
      return typeof parsed === 'object' && parsed !== null;
    } catch (e) {
      return false;
    }
  };

  const handleRawJsonChange = (projectId, value) => {
    const isValid = validateJson(value);
    setProjectState((prev) => ({
      ...prev,
      [projectId]: {
        ...prev[projectId],
        rawInput: value,
        isJsonValid: isValid
      }
    }));
  };

  const handleFileUpload = (projectId, file) => {
    if (!file) return;
    const reader = new FileReader();
    reader.onload = (e) => {
      const content = e.target.result;
      const isValid = validateJson(content);
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          rawInput: content,
          isJsonValid: isValid
        }
      }));
    };
    reader.readAsText(file);
  };

  const handleSaveManifest = async (projectId) => {
    const state = projectState[projectId];
    if (!state || !state.isJsonValid || !state.rawInput) return;

    setProjectState((prev) => ({
      ...prev,
      [projectId]: { ...prev[projectId], saving: true, errorMessage: null }
    }));

    try {
      const response = await authFetch(`${API_BASE}/projects/${projectId}/manifest`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ content: state.rawInput })
      });

      if (!response.ok) {
        const errorData = await response.json();
        throw new Error(errorData.message || 'Failed to save manifest');
      }

      const savedData = await response.json();
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          manifest: savedData,
          saving: false,
          saveSuccess: true
        }
      }));

      setTimeout(() => {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], saveSuccess: false }
        }));
      }, 3000);
    } catch (err) {
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          saving: false,
          errorMessage: err.message
        }
      }));
    }
  };

  const handleSaveGitConfig = async (projectId, repoIdentifier, defaultBranch) => {
    if (!repoIdentifier || !repoIdentifier.trim()) {
      alert('Please enter a repository in "owner/repo" format.');
      return;
    }

    setProjectState((prev) => ({
      ...prev,
      [projectId]: { ...prev[projectId], savingGitConfig: true, errorMessage: null }
    }));

    try {
      const response = await authFetch(`${API_BASE}/projects/${projectId}/git-config`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          repoIdentifier: repoIdentifier.trim(),
          defaultBranch: (defaultBranch || 'main').trim()
        })
      });

      if (!response.ok) {
        const errorData = await response.json();
        throw new Error(errorData.message || 'Failed to update Git configuration');
      }

      const updatedProject = await response.json();
      setProjects((prev) =>
        prev.map((p) => (p.id === projectId ? { ...p, ...updatedProject } : p))
      );

      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          savingGitConfig: false,
          gitConfigSuccess: true
        }
      }));

      setTimeout(() => {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], gitConfigSuccess: false }
        }));
      }, 3000);
    } catch (err) {
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          savingGitConfig: false,
          errorMessage: err.message
        }
      }));
    }
  };

  const handleSyncGit = async (projectId) => {
    // One key per logical sync: reused if the request fails and the user retries,
    // cleared on success so the next manual sync is a new operation.
    const idempotencyKey =
      projectState[projectId]?.syncIdempotencyKey || crypto.randomUUID();

    setProjectState((prev) => ({
      ...prev,
      [projectId]: {
        ...prev[projectId],
        syncingGit: true,
        errorMessage: null,
        syncIdempotencyKey: idempotencyKey
      }
    }));

    try {
      const response = await authFetch(`${API_BASE}/projects/${projectId}/sync-git`, {
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey }
      });

      if (response.status === 409) {
        throw new Error('A sync for this project is already in progress.');
      }

      if (!response.ok) {
        const errorData = await response.json().catch(() => ({}));
        throw new Error(errorData.message || 'Failed to sync manifest from GitHub');
      }

      const savedManifest = await response.json();
      setProjects((prev) =>
        prev.map((p) =>
          p.id === projectId
            ? { ...p, gitSyncStatus: 'SYNCED', lastSyncedAt: new Date().toISOString() }
            : p
        )
      );

      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          manifest: savedManifest,
          rawInput: savedManifest.rawContent || JSON.stringify(savedManifest.parsedData, null, 2),
          isJsonValid: true,
          syncingGit: false,
          syncSuccess: true,
          syncIdempotencyKey: null
        }
      }));

      setTimeout(() => {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], syncSuccess: false }
        }));
      }, 3000);
    } catch (err) {
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          syncingGit: false,
          errorMessage: err.message
        }
      }));
    }
  };

  const handleGenerateManifest = async (projectId, repoIdentifier, defaultBranch) => {
    if (!repoIdentifier || !repoIdentifier.trim()) {
      alert('Please configure a valid repository identifier first (owner/repo).');
      return;
    }

    setProjectState((prev) => ({
      ...prev,
      [projectId]: {
        ...prev[projectId],
        generatingManifest: true,
        errorMessage: null,
        generatedHighlights: null,
        detectedFiles: null
      }
    }));

    try {
      const response = await authFetch(`${API_BASE}/projects/${projectId}/generate-manifest`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          repoIdentifier: repoIdentifier.trim(),
          defaultBranch: defaultBranch.trim()
        })
      });

      if (!response.ok) {
        const errorData = await response.json();
        throw new Error(errorData.message || 'Failed to auto-generate manifest from repository');
      }

      const generated = await response.json();
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          rawInput: generated.rawJson,
          isJsonValid: true,
          generatingManifest: false,
          hasDraft: true,
          generateSuccess: true,
          generatedHighlights: generated.summaryHighlights,
          detectedFiles: generated.detectedFiles
        }
      }));

      setTimeout(() => {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], generateSuccess: false }
        }));
      }, 4000);
    } catch (err) {
      setProjectState((prev) => ({
        ...prev,
        [projectId]: {
          ...prev[projectId],
          generatingManifest: false,
          errorMessage: err.message
        }
      }));
    }
  };

  const handleCopyHandoffPackage = async (projectId) => {
    try {
      const response = await authFetch(`${API_BASE}/projects/${projectId}/handoff-package`);
      if (!response.ok) throw new Error('Failed to generate handoff package');
      const data = await response.json();

      await navigator.clipboard.writeText(data.markdownPrompt);

      setProjectState((prev) => ({
        ...prev,
        [projectId]: { ...prev[projectId], copySuccess: true }
      }));

      setTimeout(() => {
        setProjectState((prev) => ({
          ...prev,
          [projectId]: { ...prev[projectId], copySuccess: false }
        }));
      }, 3000);
    } catch (err) {
      alert(`Could not copy handoff package: ${err.message}`);
    }
  };

  return (
    <div className="app">
      <div className="container">
        {/* Navigation & Auth Bar */}
        <nav className="navbar">
          <div className="nav-brand">
            <img
              className="nav-brand-logo"
              src={`/branding/logo-${theme}mode.png`}
              alt="LLM Handoff logo"
            />
            <span className="nav-brand-badge">v1.0</span>
          </div>
          <div className="nav-auth-controls">
            <button
              type="button"
              className="theme-toggle-btn"
              onClick={toggleTheme}
              aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
              title={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
            >
              {theme === 'dark' ? '☀️' : '🌙'}
            </button>
            {token && user ? (
              <div className="user-badge">
                <span className="user-avatar" aria-hidden="true">
                  {(user.username || user.email || '?').charAt(0).toUpperCase()}
                </span>
                <span className="user-name">{user.username || user.email}</span>
                <button type="button" className="btn-logout" onClick={handleLogout}>
                  Log Out
                </button>
              </div>
            ) : (
              <button
                type="button"
                className="btn-sign-in"
                onClick={() => setIsAuthModalOpen(true)}
              >
                Sign In / Sign Up
              </button>
            )}
          </div>
        </nav>

        <header className="header">
          <h1>Deterministic LLM Handoffs</h1>
          <p className="subtitle">
            Extract, structure, and serialize developer context into model-agnostic packages via <code>.llmhandoff.json</code>
          </p>
        </header>

        {error && <div className="error">{error}</div>}

        {!token ? (
          /* Unauthenticated Lockout Landing Screen */
          <div className="lockout-banner">
            <img
              className="lockout-logo"
              src={`/branding/logo-${theme}mode.png`}
              alt="LLM Handoff logo"
            />
            <h2>Sign In to Access Your Projects</h2>
            <p>
              LLM Handoff securely isolates project state, architectural decisions, and LLM manifests per developer account.
            </p>
            <button
              type="button"
              className="lockout-btn"
              onClick={() => setIsAuthModalOpen(true)}
            >
              Sign In / Create Account
            </button>
          </div>
        ) : (
          /* Authenticated Workspace */
          <>
            {/* Project Creation */}
            <div className="form-section">
              <h2>Create New Project</h2>
              <form onSubmit={handleCreateProject}>
                <input
                  name="name"
                  value={formData.name}
                  onChange={(e) => setFormData({ ...formData, name: e.target.value })}
                  placeholder="Project Name (e.g. Acme Web Service)"
                  required
                />
                <textarea
                  name="description"
                  value={formData.description}
                  onChange={(e) => setFormData({ ...formData, description: e.target.value })}
                  placeholder="Project Description..."
                  rows="2"
                />
                <button type="submit" disabled={loading}>
                  {loading ? 'Creating...' : 'Create Project'}
                </button>
              </form>
            </div>

            {/* Expandable Project List */}
            <div className="projects-section">
              <h2>My Projects ({projects.length})</h2>
              {loading && projects.length === 0 ? (
                <p className="empty-text">Loading projects...</p>
              ) : projects.length === 0 ? (
                <p className="empty-text">No projects yet. Create one above to get started.</p>
              ) : (
                <div className="projects-list">
                  {projects.map((project) => {
                    const state = projectState[project.id] || {};
                    const isExpanded = state.expanded;
                    const manifest = state.manifest;
                    const parsed = manifest?.parsedData;
                    const activeStep = state.activeStep || 0;
                    const slideClass = (index) =>
                      `carousel-slide ${index === activeStep ? `slide-in-${state.stepDirection || 'forward'}` : ''}`;

                    return (
                      <div key={project.id} className={`project-card ${isExpanded ? 'expanded' : ''}`}>
                        <div className="project-card-header" onClick={() => toggleExpandProject(project.id)}>
                          <div className="project-title-area">
                            <h3>{project.name}</h3>
                            {project.description && <p className="project-desc">{project.description}</p>}
                          </div>
                          <div className="project-card-meta">
                            {manifest ? (
                              <span className="badge badge-active">Manifest Active</span>
                            ) : (
                              <span className="badge badge-missing">No Manifest</span>
                            )}
                            <span className="expand-chevron">{isExpanded ? '▲ Collapse' : '▼ Expand'}</span>
                          </div>
                        </div>

                        {isExpanded && (
                          <div className="project-card-body">
                            {state.errorMessage && <div className="card-error">{state.errorMessage}</div>}

                            <div className="steps-carousel" id={`steps-carousel-${project.id}`}>
                              <ol className="carousel-stepper">
                                {HANDOFF_STEPS.map((step, index) => {
                                  const isDone = index === 0 ? Boolean(project.repoIdentifier) : index === 1 ? Boolean(manifest) : false;
                                  return (
                                    <li key={step.title}>
                                      <button
                                        type="button"
                                        className={`stepper-item ${index === activeStep ? 'active' : ''} ${isDone ? 'done' : ''}`}
                                        onClick={() => goToStep(project.id, index)}
                                        aria-current={index === activeStep ? 'step' : undefined}
                                      >
                                        <span className="stepper-num">{isDone ? '✓' : index + 1}</span>
                                        <span className="stepper-label">{step.title}</span>
                                      </button>
                                    </li>
                                  );
                                })}
                              </ol>

                              <div className="carousel-viewport">
                                {/* Step 1: GitHub Integration & Sync */}
                                <section className={slideClass(0)} hidden={activeStep !== 0}>
                                  <div className="step-heading">
                                    <img className="step-brand-icon" src={`/branding/icon-${theme}mode.png`} alt="" aria-hidden="true" />
                                    <div>
                                      <span className="step-eyebrow">Step 1 of {HANDOFF_STEPS.length}</span>
                                      <h4>GitHub Integration & Sync</h4>
                                      <p className="helper-text">Connect the GitHub repository for this project and save it. If the repo already contains a <code>.llmhandoff.json</code>, use Sync to pull it in.</p>
                                    </div>
                                  </div>
                                  <div className="git-config-row">
                                    <div className="git-input-group">
                                      <label htmlFor={`repo-input-${project.id}`}>GitHub Repository (owner/repo)</label>
                                      <input
                                        type="text"
                                        placeholder="e.g. facebook/react"
                                        defaultValue={project.repoIdentifier || ''}
                                        id={`repo-input-${project.id}`}
                                      />
                                    </div>
                                    <div className="git-input-group branch-group">
                                      <label htmlFor={`branch-input-${project.id}`}>Branch</label>
                                      <input
                                        type="text"
                                        placeholder="main"
                                        defaultValue={project.defaultBranch || 'main'}
                                        id={`branch-input-${project.id}`}
                                      />
                                    </div>
                                  </div>
                                  <div className="step-actions">
                                    <button
                                      type="button"
                                      className="btn-secondary"
                                      disabled={state.savingGitConfig}
                                      onClick={() => {
                                        const repo = document.getElementById(`repo-input-${project.id}`).value;
                                        const branch = document.getElementById(`branch-input-${project.id}`).value;
                                        handleSaveGitConfig(project.id, repo, branch);
                                      }}
                                    >
                                      {state.savingGitConfig ? 'Saving...' : 'Save Repo'}
                                    </button>
                                    <button
                                      type="button"
                                      className="btn-sync"
                                      disabled={state.syncingGit || !project.repoIdentifier}
                                      onClick={() => handleSyncGit(project.id)}
                                    >
                                      {state.syncingGit ? 'Syncing...' : 'Sync from GitHub'}
                                    </button>
                                  </div>

                                  <div className="git-status-bar">
                                    <span className="git-status-item">
                                      Status: <strong className={`status-${(project.gitSyncStatus || 'NOT_CONFIGURED').toLowerCase()}`}>{project.gitSyncStatus || 'NOT_CONFIGURED'}</strong>
                                    </span>
                                    {project.lastSyncedAt && (
                                      <span className="git-status-item">
                                        Last Synced: {new Date(project.lastSyncedAt).toLocaleString()}
                                      </span>
                                    )}
                                    {project.gitSyncError && (
                                      <span className="git-status-item error-text">
                                        Error: {project.gitSyncError}
                                      </span>
                                    )}
                                    {state.gitConfigSuccess && <span className="success-text">Git config saved!</span>}
                                    {state.syncSuccess && <span className="success-text">Synced successfully!</span>}
                                  </div>
                                </section>

                                {/* Step 2: Auto-Generate Manifest & JSON editor */}
                                <section className={slideClass(1)} hidden={activeStep !== 1}>
                                  <div className="step-heading">
                                    <img className="step-brand-icon" src={`/branding/icon-${theme}mode.png`} alt="" aria-hidden="true" />
                                    <div>
                                      <span className="step-eyebrow">Step 2 of {HANDOFF_STEPS.length}</span>
                                      <h4>Auto-Generate Manifest</h4>
                                      <p className="helper-text">Inspect the saved repository to draft a <code>.llmhandoff.json</code>, review or edit it below, then save to activate it.</p>
                                    </div>
                                  </div>
                                  <div className="step-actions">
                                    <button
                                      type="button"
                                      className="btn-inspect"
                                      disabled={state.generatingManifest || !(project.repoIdentifier || document.getElementById(`repo-input-${project.id}`)?.value)}
                                      onClick={() => {
                                        const repo = document.getElementById(`repo-input-${project.id}`)?.value || project.repoIdentifier;
                                        const branch = document.getElementById(`branch-input-${project.id}`)?.value || project.defaultBranch || 'main';
                                        handleGenerateManifest(project.id, repo, branch);
                                      }}
                                      title="Inspect repo descriptors and auto-generate candidate .llmhandoff.json"
                                    >
                                      {state.generatingManifest ? 'Analyzing Repo...' : 'Auto-Generate Manifest'}
                                    </button>
                                    <span className="helper-text inline-hint">Uses the repository and branch from Step 1.</span>
                                    {state.generateSuccess && <span className="success-text">Manifest draft generated! Review below.</span>}
                                  </div>

                                  {/* Inspection Summary Highlights */}
                                  {state.generatedHighlights && (
                                    <div className="inspection-highlights-box">
                                      <h5>Repository Auto-Inspection Summary</h5>
                                      <ul className="highlights-list">
                                        {Object.entries(state.generatedHighlights).filter(([key]) => key !== 'Detected Files').map(([key, value]) => (
                                          <li key={key}><strong>{key}:</strong> {value}</li>
                                        ))}
                                      </ul>
                                      {state.detectedFiles && state.detectedFiles.length > 0 && (
                                        <div className="detected-files-list">
                                          <span>Detected Configs: </span>
                                          {state.detectedFiles.map((f, i) => (
                                            <code key={i} className="file-chip">{f}</code>
                                          ))}
                                        </div>
                                      )}
                                    </div>
                                  )}

                                  {state.hasDraft && (
                                    <p className="preview-note">Review or modify the candidate JSON below, then click "Save & Activate Manifest".</p>
                                  )}

                                  <div className="json-editor-container">
                                    <div className="editor-top-bar">
                                      <span className={`validation-badge ${state.isJsonValid ? 'valid' : 'invalid'}`}>
                                        {state.isJsonValid ? 'Valid JSON' : 'Invalid / Empty JSON'}
                                      </span>
                                    </div>
                                    <textarea
                                      className={`json-textarea ${state.isJsonValid ? 'json-valid' : state.rawInput ? 'json-invalid' : ''}`}
                                      placeholder={'{\n  "schemaVersion": "1.0",\n  "project": {\n    "name": "My App",\n    "description": "App description"\n  }\n}'}
                                      value={state.rawInput || ''}
                                      onChange={(e) => handleRawJsonChange(project.id, e.target.value)}
                                      rows={12}
                                    />
                                  </div>

                                  <div className="file-input-wrapper">
                                    <span className="file-input-hint">Already have one?</span>
                                    <label className="file-upload-btn">
                                      Choose <code>.llmhandoff.json</code> File
                                      <input
                                        type="file"
                                        accept=".json,application/json"
                                        onChange={(e) => handleFileUpload(project.id, e.target.files[0])}
                                      />
                                    </label>
                                  </div>

                                  <div className="save-action-row">
                                    <button
                                      className="btn-save-manifest"
                                      onClick={() => handleSaveManifest(project.id)}
                                      disabled={!state.isJsonValid || state.saving}
                                    >
                                      {state.saving ? 'Saving Manifest...' : 'Save & Activate Manifest'}
                                    </button>
                                    {state.saveSuccess && <span className="save-success-msg">Manifest saved and activated!</span>}
                                  </div>
                                </section>

                                {/* Step 3: Active Manifest Overview & handoff */}
                                <section className={slideClass(2)} hidden={activeStep !== 2}>
                                  <div className="step-heading manifest-header">
                                    <div className="step-heading-title">
                                      <img className="step-brand-icon" src={`/branding/icon-${theme}mode.png`} alt="" aria-hidden="true" />
                                      <div>
                                        <span className="step-eyebrow">Step 3 of {HANDOFF_STEPS.length}</span>
                                        <h4>Active Manifest Overview</h4>
                                      </div>
                                    </div>
                                    {manifest && (
                                      <button
                                        className="btn-copy-package"
                                        onClick={() => handleCopyHandoffPackage(project.id)}
                                      >
                                        {state.copySuccess ? 'Copied Prompt to Clipboard!' : 'Copy Handoff Package'}
                                      </button>
                                    )}
                                  </div>

                                  {state.loadingManifest ? (
                                    <p className="helper-text">Loading manifest data...</p>
                                  ) : parsed ? (
                                    <div className="dashboard-grid">
                                      {/* Environment info */}
                                      {parsed.environment && (
                                        <div className="dashboard-card">
                                          <h5>Environment & Tech Stack</h5>
                                          <div className="badge-group">
                                            {parsed.environment.language && <span className="chip chip-blue">{parsed.environment.language}</span>}
                                            {parsed.environment.framework && <span className="chip chip-purple">{parsed.environment.framework}</span>}
                                            {parsed.environment.database && <span className="chip chip-green">{parsed.environment.database}</span>}
                                            {parsed.environment.buildTool && <span className="chip chip-orange">{parsed.environment.buildTool}</span>}
                                            {parsed.environment.runtime && <span className="chip chip-teal">{parsed.environment.runtime}</span>}
                                          </div>
                                        </div>
                                      )}

                                      {/* Commands */}
                                      {parsed.commands && Object.keys(parsed.commands).length > 0 && (
                                        <div className="dashboard-card">
                                          <h5>Standard Commands</h5>
                                          <div className="commands-list">
                                            {Object.entries(parsed.commands).map(([k, v]) => (
                                              <div key={k} className="command-row">
                                                <span className="cmd-name">{k}:</span> <code>{v}</code>
                                              </div>
                                            ))}
                                          </div>
                                        </div>
                                      )}

                                      {/* Context Details */}
                                      {parsed.context && (
                                        <div className="dashboard-card full-width">
                                          <h5>Context & Directives</h5>
                                          {parsed.context.architecture && (
                                            <p className="architecture-text">{parsed.context.architecture}</p>
                                          )}
                                          {parsed.context.decisions && parsed.context.decisions.length > 0 && (
                                            <div className="checklist-block">
                                              <strong>Key Decisions:</strong>
                                              <ul>
                                                {parsed.context.decisions.map((d, i) => (
                                                  <li key={i}>{d}</li>
                                                ))}
                                              </ul>
                                            </div>
                                          )}
                                          {parsed.context.rules && parsed.context.rules.length > 0 && (
                                            <div className="checklist-block">
                                              <strong>Development Rules:</strong>
                                              <ul>
                                                {parsed.context.rules.map((r, i) => (
                                                  <li key={i}>{r}</li>
                                                ))}
                                              </ul>
                                            </div>
                                          )}
                                        </div>
                                      )}
                                    </div>
                                  ) : (
                                    <div className="empty-manifest-box">
                                      <p>No manifest uploaded yet for this project.</p>
                                      <p className="sub">Generate, paste, or upload a <code>.llmhandoff.json</code> in Step 2 to enable deterministic prompt handoffs.</p>
                                    </div>
                                  )}
                                </section>
                              </div>

                              <div className="carousel-nav">
                                <button
                                  type="button"
                                  className="btn-carousel"
                                  disabled={activeStep === 0}
                                  onClick={() => goToStep(project.id, activeStep - 1)}
                                >
                                  ← Back
                                </button>
                                <span className="carousel-dots" aria-hidden="true">
                                  {HANDOFF_STEPS.map((step, index) => (
                                    <span key={step.title} className={`carousel-dot ${index === activeStep ? 'active' : ''}`} />
                                  ))}
                                </span>
                                <button
                                  type="button"
                                  className="btn-carousel btn-carousel-next"
                                  disabled={activeStep === HANDOFF_STEPS.length - 1}
                                  onClick={() => goToStep(project.id, activeStep + 1)}
                                >
                                  Next →
                                </button>
                              </div>
                            </div>
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          </>
        )}

        {/* Authentication Modal */}
        <AuthModal
          isOpen={isAuthModalOpen}
          onClose={() => setIsAuthModalOpen(false)}
          onAuthSuccess={handleAuthSuccess}
        />
      </div>
    </div>
  );
}

export default App;
