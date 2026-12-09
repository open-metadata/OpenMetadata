/*
 *  Copyright 2022 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { ChevronRight } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import {
  FunctionComponent,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { Link } from 'react-router-dom';
import { BREADCRUMB_SEPARATOR } from '../../../constants/constants';
import TitleBreadcrumbSkeleton from '../Skeleton/BreadCrumb/TitleBreadcrumbSkeleton.component';
import './title-breadcrumb.less';
import { TitleBreadcrumbProps, TitleLink } from './TitleBreadcrumb.interface';

const TitleBreadcrumb: FunctionComponent<TitleBreadcrumbProps> = ({
  titleLinks,
  className = '',
  noLink = false,
  loading = false,
  widthDeductions,
  useCustomArrow = false,
}: TitleBreadcrumbProps) => {
  const [screenWidth, setScreenWidth] = useState(window.innerWidth);

  const finalWidthOfBreadcrumb = useMemo(() => {
    return (
      screenWidth -
      (widthDeductions ?? 0) - // Any extra deductions due to sibling elements of breadcrumb
      (titleLinks.length - 1) * 25 - // Deduction for every arrow between each titleLink name
      80 // Deduction due to margin of the container on both sides
    );
  }, [screenWidth, titleLinks, widthDeductions]);

  const maxWidth = useMemo(() => {
    return finalWidthOfBreadcrumb / titleLinks.length;
  }, [finalWidthOfBreadcrumb, titleLinks.length]);

  const changeWidth = useCallback(() => {
    setScreenWidth(window.innerWidth);
  }, []);

  const renderBreadcrumb = (
    index: number,
    link: TitleLink,
    classes: string
  ) => {
    if (link.url) {
      return (
        <Link
          className={classes}
          style={{
            maxWidth,
          }}
          to={link.url}>
          {link.icon}
          {link.name}
        </Link>
      );
    }

    return (
      <>
        <span
          className={classNames(classes, 'inactive-link cursor-text')}
          data-testid="inactive-link"
          style={{
            maxWidth,
          }}>
          {link.icon}
          {link.name}
        </span>
        {noLink &&
          index < titleLinks.length - 1 &&
          (useCustomArrow ? (
            <ChevronRight className="tw:mx-1 tw:size-3.5 tw:shrink-0 tw:text-fg-quaternary" />
          ) : (
            <span className="text-xss text-grey-muted">{'>'}</span>
          ))}
      </>
    );
  };

  useEffect(() => {
    window.addEventListener('resize', changeWidth);

    return () => {
      window.removeEventListener('resize', changeWidth);
    };
  }, []);

  return (
    <TitleBreadcrumbSkeleton loading={loading}>
      <nav
        className={classNames('breadcrumb-container', className)}
        data-testid="breadcrumb">
        <ol className="rounded-4 text-sm font-regular d-flex flex-wrap">
          {titleLinks.map((link, index) => {
            const classes =
              'link-title truncate' + (link.activeTitle ? ' font-medium' : '');

            return (
              <li
                className="d-flex items-center breadcrumb-item"
                data-testid="breadcrumb-link"
                // Names repeat (a database and its schema both called
                // `default`) and can be empty; a crumb's level is its identity
                // and crumbs never reorder.
                // eslint-disable-next-line react/no-array-index-key
                key={`${index}-${link.name}`}>
                {link.imgSrc ? (
                  <img alt="" className="inline h-5 m-r-xs" src={link.imgSrc} />
                ) : null}
                {index < titleLinks.length - 1 && !noLink ? (
                  <>
                    <Link
                      className={classes}
                      style={{ maxWidth }}
                      to={link.url}>
                      {link.icon}
                      {link.name}
                    </Link>
                    {useCustomArrow ? (
                      <ChevronRight className="tw:mx-1 tw:size-3.5 tw:shrink-0 tw:text-fg-quaternary" />
                    ) : (
                      <span className="text-sm font-regular p-x-xs text-grey-muted">
                        {BREADCRUMB_SEPARATOR}
                      </span>
                    )}
                  </>
                ) : (
                  renderBreadcrumb(index, link, classes)
                )}
              </li>
            );
          })}
        </ol>
      </nav>
    </TitleBreadcrumbSkeleton>
  );
};

export default TitleBreadcrumb;
