/**
 * Custom hook for managing SonarQube projects and metrics
 * Handles fetching, filtering, and managing SonarQube data from the backend API
 *
 * Converted from: sonarqube.html (Alpine.js logic)
 */

import { useState, useEffect, useCallback, useRef } from 'react';
import { SonarQubeProject, SonarQubeMetrics, NewSonarQubeProject } from '../types/sonarqube';
import apiClient from '../utils/apiClient';
import { classifyApiError } from '../utils/k8sApiError';

interface UseSonarQubeReturn {
  projects: SonarQubeProject[];
  selectedProjectId: string;
  metrics: SonarQubeMetrics | null;
  isLoading: boolean;
  isRefreshing: boolean;
  error: string;
  /** The project list itself failed to load, so "No projects" would be wrong. */
  projectsFailed: boolean;
  modalError: string;
  setSelectedProjectId: (id: string) => void;
  refreshMetrics: () => void;
  reload: () => void;
  addProject: (project: NewSonarQubeProject) => Promise<void>;
  deleteProject: (projectId: number) => Promise<void>;
}

/**
 * A sentence for the page. The endpoints answer failures with an empty body, so apiClient's message
 * was a bare "HTTP 503: ".
 */
const describeError = (err: unknown, what: 'projects' | 'metrics'): string => {
  const { kind, status } = classifyApiError(err);
  if (kind === 'network') return 'The XamOps server could not be reached.';
  if (kind === 'unauthorized') return 'Your session has expired. Sign in again.';
  if (what === 'metrics') {
    if (status === 404) return 'This project no longer exists in XamOps.';
    if (status === 503) return 'SonarQube did not return metrics for this project. Check the server URL, project key and token.';
    return 'Metrics could not be loaded from SonarQube.';
  }
  return 'The SonarQube project list could not be loaded.';
};

export const useSonarQube = (): UseSonarQubeReturn => {
  const [projects, setProjects] = useState<SonarQubeProject[]>([]);
  const [selectedProjectId, setSelectedProjectIdState] = useState<string>('');
  const [metrics, setMetrics] = useState<SonarQubeMetrics | null>(null);
  // Two flags, so the project load finishing cannot clear "loading" while the metrics it started
  // are still in flight (the page briefly rendered blank on first load).
  const [projectsLoading, setProjectsLoading] = useState(true);
  const [metricsLoading, setMetricsLoading] = useState(false);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [error, setError] = useState('');
  const [projectsFailed, setProjectsFailed] = useState(false);
  const [modalError, setModalError] = useState('');

  // Increments per metrics request. Only the latest request may write state, so a slow answer for
  // a project you switched away from can no longer replace the current project's metrics.
  const metricsRequest = useRef(0);

  /**
   * Fetch metrics for a specific project
   */
  const fetchMetrics = useCallback(async (projectId: string) => {
    const request = ++metricsRequest.current;
    if (!projectId) {
      setMetrics(null);
      setError('');
      setMetricsLoading(false);
      sessionStorage.removeItem('sonarSelectedProjectId');
      return;
    }

    sessionStorage.setItem('sonarSelectedProjectId', projectId);
    setMetricsLoading(true);
    setError('');
    setMetrics(null);

    try {
      const data = await apiClient.get<SonarQubeMetrics>(`/api/xamops/sonarqube/projects/${projectId}/metrics`);
      if (request !== metricsRequest.current) return;
      setMetrics(data);
    } catch (err: any) {
      if (request !== metricsRequest.current) return;
      console.error('❌ Failed to fetch metrics:', err);
      setError(describeError(err, 'metrics'));
    } finally {
      if (request === metricsRequest.current) setMetricsLoading(false);
    }
  }, []);

  /**
   * Fetch all projects from backend
   */
  const fetchProjects = useCallback(async (autoSelect = false) => {
    setProjectsLoading(true);
    setError('');
    setProjectsFailed(false);

    try {
      const data = await apiClient.get<SonarQubeProject[]>('/api/xamops/sonarqube/projects');
      setProjects(data || []);

      if (autoSelect && data && data.length > 0) {
        const savedProjectId = sessionStorage.getItem('sonarSelectedProjectId');
        const id = savedProjectId && data.some(p => p.id.toString() === savedProjectId)
          ? savedProjectId
          : data[0].id.toString();
        setSelectedProjectIdState(id);
        // Not awaited: metricsLoading keeps the page in its loading state until this settles.
        fetchMetrics(id);
      }
    } catch (err: any) {
      console.error('❌ Failed to fetch SonarQube projects:', err);
      setError(describeError(err, 'projects'));
      setProjectsFailed(true);
      setProjects([]);
    } finally {
      setProjectsLoading(false);
    }
  }, [fetchMetrics]);

  /**
   * Refresh metrics for current project
   */
  const refreshMetrics = useCallback(async () => {
    if (!selectedProjectId) return;

    setIsRefreshing(true);
    try {
      await fetchMetrics(selectedProjectId);
    } finally {
      setIsRefreshing(false);
    }
  }, [selectedProjectId, fetchMetrics]);

  /** Retry after a failure: the project list if that failed, else the current project's metrics. */
  const reload = useCallback(() => {
    if (projectsFailed || !selectedProjectId) {
      fetchProjects(true);
    } else {
      fetchMetrics(selectedProjectId);
    }
  }, [projectsFailed, selectedProjectId, fetchProjects, fetchMetrics]);

  /**
   * Add new project
   */
  const addProject = useCallback(async (project: NewSonarQubeProject) => {
    setModalError('');

    try {
      await apiClient.post('/api/xamops/sonarqube/projects', project);
      // Refetch projects without auto-selecting
      await fetchProjects(false);
    } catch (err: any) {
      console.error('❌ Failed to add project:', err);
      const errorMessage = err?.message || 'Failed to add project. Please try again.';
      setModalError(errorMessage);
      throw err;
    }
  }, [fetchProjects]);

  /**
   * Delete project
   */
  const deleteProject = useCallback(async (projectId: number) => {
    setModalError('');

    try {
      await apiClient.delete(`/api/xamops/sonarqube/projects/${projectId}`);

      // Refetch projects
      await fetchProjects(false);

      // Clear selection if deleted project was selected
      if (selectedProjectId === projectId.toString()) {
        metricsRequest.current++;
        setSelectedProjectIdState('');
        setMetrics(null);
        setMetricsLoading(false);
        sessionStorage.removeItem('sonarSelectedProjectId');
      }
    } catch (err: any) {
      console.error('❌ Failed to delete project:', err);
      const errorMessage = err?.message || 'Failed to delete project. Please try again.';
      setModalError(errorMessage);
      throw err;
    }
  }, [selectedProjectId, fetchProjects]);

  /**
   * Set selected project and load its metrics
   */
  const setSelectedProjectId = useCallback((id: string) => {
    setSelectedProjectIdState(id);
    fetchMetrics(id);
  }, [fetchMetrics]);

  // Fetch projects on mount
  useEffect(() => {
    fetchProjects(true);
  }, [fetchProjects]);

  return {
    projects,
    selectedProjectId,
    metrics,
    isLoading: projectsLoading || metricsLoading,
    isRefreshing,
    error,
    projectsFailed,
    modalError,
    setSelectedProjectId,
    refreshMetrics,
    reload,
    addProject,
    deleteProject,
  };
};
