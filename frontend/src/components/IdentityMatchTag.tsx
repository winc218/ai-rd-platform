import React from 'react';
import { Space, Tag, Tooltip } from 'antd';
import { CheckCircleFilled, CloseCircleFilled, MinusCircleFilled } from '@ant-design/icons';
import { IDENTITY_CHECK_LABEL } from '../api/identity';

/**
 * 提交身份匹配状态标签（对齐 IdentityCheckResult）。
 *
 * <p>OK 绿色（一致）/ MISMATCH 红色（不一致）/ NOT_MAINTAINED 灰色（未维护身份）；
 * 另含凭据缺失（CREDENTIAL_MISSING）/ 失效（CREDENTIAL_INVALID）红色提示。</p>
 */
export default function IdentityMatchTag({ result }: { result?: string | null }) {
  if (!result) {
    return <Tag style={{ fontSize: 11 }}>未校验</Tag>;
  }
  const label = IDENTITY_CHECK_LABEL[result] || result;
  if (result === 'OK') {
    return (
      <Tag color="green" icon={<CheckCircleFilled />} style={{ fontSize: 11 }}>
        {label}
      </Tag>
    );
  }
  if (result === 'NOT_MAINTAINED') {
    return (
      <Tooltip title="牵头人未维护 gitName/gitEmail（到「用户管理」维护 Git 身份）">
        <Tag icon={<MinusCircleFilled />} style={{ fontSize: 11 }}>
          {label}
        </Tag>
      </Tooltip>
    );
  }
  if (result === 'CREDENTIAL_MISSING' || result === 'CREDENTIAL_INVALID') {
    return (
      <Tooltip title="牵头人个人 Git 凭据缺失或失效（到「我的 Git 凭据」重新绑定）">
        <Tag color="orange" style={{ fontSize: 11 }}>
          {label}
        </Tag>
      </Tooltip>
    );
  }
  return (
    <Space size={4}>
      <Tag color="red" icon={<CloseCircleFilled />} style={{ fontSize: 11 }}>
        {label}
      </Tag>
    </Space>
  );
}
