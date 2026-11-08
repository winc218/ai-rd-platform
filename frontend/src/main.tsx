import React from 'react';
import ReactDOM from 'react-dom/client';
import { ConfigProvider } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import App from './App';
import ThemeBridge from './theme/ThemeBridge';
import { antdTheme } from './theme/antdTheme';
import './index.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <ConfigProvider locale={zhCN} theme={antdTheme}>
      <ThemeBridge>
        <App />
      </ThemeBridge>
    </ConfigProvider>
  </React.StrictMode>
);
