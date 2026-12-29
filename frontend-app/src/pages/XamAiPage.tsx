import React from 'react';
import XamAiDrawer from '../components/XamAI/XamAiDrawer';

/**
 * XamAI on a page of its own, for longer investigations: saved chats down the side, the conversation in the middle.
 * It is the same conversation as the drawer (one XamAI state for the app), and the drawer hides while this page is open.
 */
const XamAiPage: React.FC = () => (
  <div className="flex-1 flex min-h-0" style={{ height: 'calc(100dvh - 56px)' }}>
    <XamAiDrawer variant="page" />
  </div>
);

export default XamAiPage;
